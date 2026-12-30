package com.kiosq.zledger.procurement;

import com.kiosq.zledger.catalog.CatalogPort;
import com.kiosq.zledger.dto.LocationResponse;
import com.kiosq.zledger.dto.PageResponse;
import com.kiosq.zledger.infrastructure.Documents;
import com.kiosq.zledger.infrastructure.ResourceConflictException;
import com.kiosq.zledger.inventory.StockPort;
import com.kiosq.zledger.inventory.StockPort.Movement;
import com.kiosq.zledger.inventory.StockPort.MovementType;
import com.kiosq.zledger.procurement.TransferRepository.Item;
import com.kiosq.zledger.procurement.TransferRepository.Loaded;
import com.kiosq.zledger.procurement.TransferRepository.Transfer;
import com.kiosq.zledger.procurement.TransferResponse.Status;
import com.kiosq.zledger.service.LocationService;
import jakarta.persistence.EntityNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Pengiriman pusat distribusi ke toko. Barang yang sudah berangkat tidak ada di stok mana pun sampai toko menghitungnya.
 */
@Service
@RequiredArgsConstructor
class TransferService {

    private final TransferRepository repository;
    private final PurchaseOrderRepository keys;
    private final StockPort stock;
    private final CatalogPort catalog;
    private final LocationService locations;

    @Transactional
    public TransferResponse create(TransferRequest.Create request, String actor, String key) {
        String hash = Documents.fingerprint(request);
        keys.serialize("transfer:" + actor, key);
        Optional<Transfer> earlier = repository.findByKey(actor, key);
        if (earlier.isPresent()) {
            Documents.requireSame(earlier.get().requestHash(), hash);
            return view(earlier.get());
        }
        requireType(request.fromId(), "DC", " bukan pusat distribusi");
        requireType(request.toId(), "STORE", " bukan toko");
        UUID id = UUID.randomUUID();
        repository.insert(id, Documents.number("KRM"), request, Documents.blankToNull(request.note()), actor, key, hash,
                Goods.names(catalog, request.items().stream().map(TransferRequest.Line::sku).toList()));
        return get(id);
    }

    /**
     * Barang keluar dari DC, batch yang paling cepat kedaluwarsa lebih dulu. Boleh kurang dari permintaan; sisanya
     * diminta lagi lewat usulan restock.
     */
    @Transactional
    public TransferResponse dispatch(UUID id, TransferRequest.Dispatch request, String actor) {
        Transfer transfer = repository.lock(id).orElseThrow(() -> notFound(id));
        Map<String, Integer> sending = new HashMap<>();
        for (TransferRequest.Line line : request.items()) {
            if (sending.put(line.sku(), line.quantity()) != null) {
                throw new IllegalArgumentException("Satu barang hanya boleh satu baris");
            }
        }
        Map<String, Item> requested = repository.items(List.of(id)).get(id).stream()
                .collect(Collectors.toMap(Item::sku, Function.identity()));
        // Tombol yang terkirim dua kali dijawab sama, tidak mengirim dua kali.
        if (transfer.status() == Status.IN_TRANSIT && requested.values().stream()
                .allMatch(item -> item.sent() == sending.getOrDefault(item.sku(), 0))) {
            return view(transfer);
        }
        requireStatus(transfer, Status.REQUESTED);
        sending.forEach((sku, quantity) -> {
            Item item = requested.get(sku);
            if (item == null) {
                throw new IllegalArgumentException(sku + " tidak ada di pengiriman ini");
            }
            if (quantity > item.quantity()) {
                throw new IllegalArgumentException("Yang diminta hanya " + item.quantity() + " " + item.name());
            }
        });
        List<StockPort.Posted> posted = stock.post(sending.entrySet().stream().map(line -> new Movement(
                transfer.fromId(), line.getKey(), MovementType.TRANSFER_OUT, -line.getValue(), "TRANSFER",
                id.toString(), line.getKey(), actor)).toList());
        int lineNo = 0;
        for (StockPort.Posted movement : posted) {
            repository.sent(id, movement.sku(), sending.get(movement.sku()));
            for (StockPort.Share share : movement.shares()) {
                repository.load(id, ++lineNo, movement.sku(), share);
            }
        }
        repository.dispatched(id, actor);
        return get(id);
    }

    /** Toko menghitung tiap batch. Selisihnya tercatat di pengiriman ini dan tidak masuk stok mana pun. */
    @Transactional
    public TransferResponse receive(UUID id, TransferRequest.Receive request, String actor) {
        Transfer transfer = repository.lock(id).orElseThrow(() -> notFound(id));
        Map<Integer, Integer> counted = new HashMap<>();
        for (TransferRequest.Counted line : request.loads()) {
            if (counted.put(line.lineNo(), line.received()) != null) {
                throw new IllegalArgumentException("Baris " + line.lineNo() + " diisi dua kali");
            }
        }
        List<Loaded> loads = repository.loads(id);
        if (transfer.status() == Status.RECEIVED && counted.size() == loads.size() && loads.stream()
                .allMatch(load -> Objects.equals(load.received(), counted.get(load.lineNo())))) {
            return view(transfer);
        }
        requireStatus(transfer, Status.IN_TRANSIT);
        if (!counted.keySet().equals(loads.stream().map(Loaded::lineNo).collect(Collectors.toSet()))) {
            throw new IllegalArgumentException("Hitung semua baris muatan, isi 0 untuk yang tidak sampai");
        }
        List<Movement> movements = new ArrayList<>();
        for (Loaded load : loads) {
            int received = counted.get(load.lineNo());
            if (received > load.quantity()) {
                throw new IllegalArgumentException("Yang dikirim hanya " + load.quantity() + " " + load.sku());
            }
            repository.received(id, load.lineNo(), received);
            if (received > 0) {
                movements.add(new Movement(transfer.toId(), load.sku(), MovementType.TRANSFER_IN, received, "TRANSFER",
                        id.toString(), String.valueOf(load.lineNo()), actor, load.lotId()));
            }
        }
        stock.post(movements);
        repository.arrived(id, actor);
        return get(id);
    }

    @Transactional
    public TransferResponse cancel(UUID id) {
        requireStatus(repository.lock(id).orElseThrow(() -> notFound(id)), Status.REQUESTED);
        repository.cancel(id);
        return get(id);
    }

    @Transactional(readOnly = true)
    public Transfer find(UUID id) {
        return repository.find(id).orElseThrow(() -> notFound(id));
    }

    @Transactional(readOnly = true)
    public TransferResponse get(UUID id) {
        return view(find(id));
    }

    @Transactional(readOnly = true)
    public PageResponse<TransferResponse> search(UUID fromId, UUID toId, Collection<Status> statuses, int page,
                                                 int size) {
        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), 100);
        List<Transfer> found = repository.search(fromId, toId, statuses, safePage, safeSize);
        Map<UUID, List<Item>> items = repository.items(found.stream().map(Transfer::id).toList());
        Map<UUID, LocationResponse> places = locations.byId(found.stream()
                .flatMap(transfer -> Stream.of(transfer.fromId(), transfer.toId())).collect(Collectors.toSet()));
        return PageResponse.of(found.stream().map(transfer -> view(transfer, places,
                        items.getOrDefault(transfer.id(), List.of()), List.of())).toList(),
                repository.count(fromId, toId, statuses), safePage, safeSize);
    }

    private TransferResponse view(Transfer transfer) {
        List<Item> items = repository.items(List.of(transfer.id())).getOrDefault(transfer.id(), List.of());
        Map<String, String> names = items.stream().collect(Collectors.toMap(Item::sku, Item::name));
        List<Loaded> loads = repository.loads(transfer.id());
        Map<UUID, StockPort.Lot> lots = stock.lots(
                loads.stream().map(Loaded::lotId).filter(Objects::nonNull).collect(Collectors.toSet()));
        return view(transfer, locations.byId(List.of(transfer.fromId(), transfer.toId())), items,
                loads.stream().map(load -> {
                    StockPort.Lot lot = load.lotId() == null ? null : lots.get(load.lotId());
                    return new TransferResponse.Load(load.lineNo(), load.sku(), names.get(load.sku()),
                            lot == null ? null : lot.code(), lot == null ? null : lot.expiresOn(), load.quantity(),
                            load.received());
                }).toList());
    }

    private static TransferResponse view(Transfer t, Map<UUID, LocationResponse> places, List<Item> items,
                                         List<TransferResponse.Load> loads) {
        LocationResponse from = places.get(t.fromId());
        LocationResponse to = places.get(t.toId());
        return new TransferResponse(t.id(), t.number(), t.status(), t.fromId(), from == null ? "" : from.name(),
                t.toId(), to == null ? "" : to.name(), t.note(), t.createdBy(), t.dispatchedBy(), t.dispatchedAt(),
                t.receivedBy(), t.receivedAt(), t.createdAt(),
                items.stream().map(item -> new TransferResponse.Item(item.sku(), item.name(), item.quantity(),
                        item.sent())).toList(), loads);
    }

    private void requireType(UUID id, String type, String message) {
        LocationResponse place = locations.get(id, false);
        if (!type.equals(place.type())) {
            throw new IllegalArgumentException(place.name() + message);
        }
    }

    private static void requireStatus(Transfer transfer, Status expected) {
        if (transfer.status() != expected) {
            throw new ResourceConflictException("Status " + transfer.number() + " sudah " + transfer.status()
                    + ". Muat ulang halaman");
        }
    }

    private static EntityNotFoundException notFound(UUID id) {
        return new EntityNotFoundException("Pengiriman tidak ditemukan: " + id);
    }
}
