package com.kiosq.zledger.procurement;

import com.kiosq.zledger.catalog.CatalogPort;
import com.kiosq.zledger.dto.LocationResponse;
import com.kiosq.zledger.dto.PageResponse;
import com.kiosq.zledger.infrastructure.Documents;
import com.kiosq.zledger.infrastructure.ResourceConflictException;
import com.kiosq.zledger.inventory.StockPort;
import com.kiosq.zledger.inventory.StockPort.Movement;
import com.kiosq.zledger.inventory.StockPort.MovementType;
import com.kiosq.zledger.procurement.PurchaseOrderRepository.Item;
import com.kiosq.zledger.procurement.PurchaseOrderRepository.Order;
import com.kiosq.zledger.procurement.PurchaseOrderRequest.ReceiptLine;
import com.kiosq.zledger.procurement.PurchaseOrderResponse.Status;
import com.kiosq.zledger.service.LocationService;
import jakarta.persistence.EntityNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Pesanan pembelian dari draf sampai barangnya diterima di pusat distribusi.
 */
@Service
@RequiredArgsConstructor
class PurchaseOrderService {

    private static final Set<Status> RECEIVABLE = Set.of(Status.ORDERED, Status.PARTIALLY_RECEIVED);

    private final PurchaseOrderRepository repository;
    private final SupplierService suppliers;
    private final SupplierRepository supplierRepository;
    private final StockPort stock;
    private final CatalogPort catalog;
    private final LocationService locations;

    @Transactional
    public PurchaseOrderResponse create(PurchaseOrderRequest.Create request, String actor, String key) {
        String hash = Documents.fingerprint(request);
        repository.serialize("po:" + actor, key);
        Optional<Order> earlier = repository.findByKey(actor, key);
        if (earlier.isPresent()) {
            Documents.requireSame(earlier.get().requestHash(), hash);
            return view(earlier.get());
        }
        suppliers.requireActive(request.supplierId());
        LocationResponse dc = locations.get(request.dcId(), false);
        if (!"DC".equals(dc.type())) {
            throw new IllegalArgumentException(dc.name() + " bukan pusat distribusi");
        }
        UUID id = UUID.randomUUID();
        Map<String, String> names = names(request.items());
        repository.insert(id, Documents.number("PO"), request, Documents.blankToNull(request.note()), actor, key, hash);
        repository.replaceItems(id, request.items(), names);
        return get(id);
    }

    @Transactional
    public PurchaseOrderResponse update(UUID id, PurchaseOrderRequest.Update request) {
        lock(id, Set.of(Status.DRAFT));
        Map<String, String> names = names(request.items());
        repository.updateHeader(id, request.expectedOn(), Documents.blankToNull(request.note()));
        repository.replaceItems(id, request.items(), names);
        return get(id);
    }

    /** Menandai draf sudah dikirim ke supplier. Setelah ini isinya tidak bisa diubah. */
    @Transactional
    public PurchaseOrderResponse place(UUID id) {
        Order order = lock(id, Set.of(Status.DRAFT));
        suppliers.requireActive(order.supplierId());
        List<String> unpriced = repository.items(List.of(id)).get(id).stream()
                .filter(item -> item.unitCost() == 0).map(Item::name).toList();
        if (!unpriced.isEmpty()) {
            throw new IllegalArgumentException("Isi dulu harga beli untuk " + String.join(", ", unpriced));
        }
        repository.setStatus(id, Status.ORDERED);
        return get(id);
    }

    @Transactional
    public PurchaseOrderResponse cancel(UUID id) {
        lock(id, Set.of(Status.DRAFT, Status.ORDERED));
        repository.setStatus(id, Status.CANCELLED);
        return get(id);
    }

    /** Sisanya tidak akan dikirim supplier. */
    @Transactional
    public PurchaseOrderResponse close(UUID id) {
        lock(id, Set.of(Status.PARTIALLY_RECEIVED));
        repository.setStatus(id, Status.CLOSED);
        return get(id);
    }

    /**
     * Mencatat barang datang. Boleh berkali-kali sampai jumlah pesanannya terpenuhi; kelebihan ditolak. Barang yang
     * ditolak tidak masuk stok dan tidak mengurangi sisa pesanan, karena supplier bisa mengirim gantinya.
     */
    @Transactional
    public PurchaseOrderResponse receive(UUID id, PurchaseOrderRequest.Receipt request, String actor, String key) {
        String hash = Documents.fingerprint(request);
        // PO dikunci sebelum kuncinya dicari, jadi permintaan kembar menunggu di sini.
        Order order = repository.lock(id).orElseThrow(() -> notFound(id));
        Optional<PurchaseOrderRepository.Receipt> earlier = repository.receiptByKey(id, key);
        if (earlier.isPresent()) {
            Documents.requireSame(earlier.get().requestHash(), hash);
            return get(id);
        }
        requireStatus(order, RECEIVABLE);
        List<ReceiptLine> lines = normalized(request.lines());
        Map<String, Integer> accepted = requireWithinOrder(id, lines);

        UUID receiptId = UUID.randomUUID();
        repository.insertReceipt(receiptId, Documents.number("TRM"), id, Documents.blankToNull(request.deliveryNote()),
                actor, key, hash);
        List<Movement> movements = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            ReceiptLine line = lines.get(i);
            UUID lotId = line.accepted() == 0 ? null
                    : stock.lot(line.sku(), line.lotCode(), line.expiresOn()).id();
            repository.insertReceiptLine(receiptId, i + 1, line, lotId);
            if (lotId != null) {
                movements.add(new Movement(order.dcId(), line.sku(), MovementType.RECEIPT, line.accepted(),
                        "RECEIPT", receiptId.toString(), String.valueOf(i + 1), actor, lotId));
            }
        }
        accepted.forEach((sku, quantity) -> repository.addReceived(id, sku, quantity));
        stock.post(movements);
        if (!movements.isEmpty()) {
            boolean complete = repository.items(List.of(id)).get(id).stream()
                    .allMatch(item -> item.received() == item.quantity());
            repository.setStatus(id, complete ? Status.RECEIVED : Status.PARTIALLY_RECEIVED);
        }
        return get(id);
    }

    /** Diurutkan, supaya dua penerimaan yang memuat batch sama tidak saling menunggu. */
    private static List<ReceiptLine> normalized(List<ReceiptLine> lines) {
        Set<String> seen = new HashSet<>();
        return lines.stream().map(line -> {
            String code = Documents.blankToNull(line.lotCode());
            String reason = Documents.blankToNull(line.rejectReason());
            if (line.accepted() + line.rejected() == 0) {
                throw new IllegalArgumentException("Isi jumlah diterima atau ditolak untuk " + line.sku());
            }
            if (line.accepted() > 0 && code == null) {
                throw new IllegalArgumentException("Kode batch wajib untuk " + line.sku());
            }
            if (line.rejected() > 0 && reason == null) {
                throw new IllegalArgumentException("Tulis alasan penolakan " + line.sku());
            }
            code = code == null ? null : code.toUpperCase(Locale.ROOT);
            if (!seen.add(line.sku() + "|" + code)) {
                throw new IllegalArgumentException("Batch " + code + " dari " + line.sku() + " diisi dua kali");
            }
            return new ReceiptLine(line.sku(), code, line.expiresOn(), line.accepted(), line.rejected(), reason);
        }).sorted(Comparator.comparing(ReceiptLine::sku)
                .thenComparing(ReceiptLine::lotCode, Comparator.nullsLast(Comparator.naturalOrder()))).toList();
    }

    private Map<String, Integer> requireWithinOrder(UUID id, List<ReceiptLine> lines) {
        Map<String, Item> ordered = repository.items(List.of(id)).get(id).stream()
                .collect(Collectors.toMap(Item::sku, Function.identity()));
        Map<String, Integer> accepted = new HashMap<>();
        for (ReceiptLine line : lines) {
            Item item = ordered.get(line.sku());
            if (item == null) {
                throw new IllegalArgumentException(line.sku() + " tidak ada di pesanan ini");
            }
            int total = accepted.merge(line.sku(), line.accepted(), Math::addExact);
            int left = item.quantity() - item.received();
            if (total > left) {
                throw new ResourceConflictException("Diterima " + total + " " + item.name()
                        + ", padahal sisa pesanan hanya " + left);
            }
        }
        return accepted;
    }

    @Transactional(readOnly = true)
    public PurchaseOrderResponse get(UUID id) {
        return view(repository.find(id).orElseThrow(() -> notFound(id)));
    }

    @Transactional(readOnly = true)
    public UUID dcOf(UUID id) {
        return repository.find(id).orElseThrow(() -> notFound(id)).dcId();
    }

    @Transactional(readOnly = true)
    public PageResponse<PurchaseOrderResponse> search(UUID dcId, Collection<Status> statuses, int page, int size) {
        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), 100);
        List<Order> orders = repository.search(dcId, statuses, safePage, safeSize);
        Map<UUID, List<Item>> items = repository.items(orders.stream().map(Order::id).toList());
        Map<UUID, SupplierResponse> bySupplier = supplierRepository.find(
                orders.stream().map(Order::supplierId).collect(Collectors.toSet()));
        Map<UUID, LocationResponse> byDc = locations.byId(orders.stream().map(Order::dcId).collect(Collectors.toSet()));
        return PageResponse.of(orders.stream().map(order -> view(order, bySupplier, byDc,
                        items.getOrDefault(order.id(), List.of()), List.of())).toList(),
                repository.count(dcId, statuses), safePage, safeSize);
    }

    private PurchaseOrderResponse view(Order order) {
        List<PurchaseOrderRepository.Receipt> receipts = repository.receipts(order.id());
        Map<UUID, List<PurchaseOrderResponse.ReceiptLine>> lines = repository.receiptLines(
                receipts.stream().map(PurchaseOrderRepository.Receipt::id).toList());
        return view(order, supplierRepository.find(List.of(order.supplierId())), locations.byId(List.of(order.dcId())),
                repository.items(List.of(order.id())).getOrDefault(order.id(), List.of()),
                receipts.stream().map(receipt -> new PurchaseOrderResponse.Receipt(receipt.id(), receipt.number(),
                        receipt.deliveryNote(), receipt.receivedBy(), receipt.createdAt(),
                        lines.getOrDefault(receipt.id(), List.of()))).toList());
    }

    private static PurchaseOrderResponse view(Order order, Map<UUID, SupplierResponse> suppliers,
                                              Map<UUID, LocationResponse> places, List<Item> items,
                                              List<PurchaseOrderResponse.Receipt> receipts) {
        LocationResponse dc = places.get(order.dcId());
        return new PurchaseOrderResponse(order.id(), order.number(), order.status(), order.supplierId(),
                suppliers.get(order.supplierId()).name(), order.dcId(), dc == null ? "" : dc.name(),
                order.expectedOn(), order.note(),
                items.stream().mapToLong(item -> item.unitCost() * item.quantity()).sum(), order.createdBy(),
                order.orderedAt(), order.createdAt(),
                items.stream().map(item -> new PurchaseOrderResponse.Item(item.sku(), item.name(), item.quantity(),
                        item.unitCost(), item.received())).toList(), receipts);
    }

    private Map<String, String> names(List<PurchaseOrderRequest.Line> lines) {
        return Goods.names(catalog, lines.stream().map(PurchaseOrderRequest.Line::sku).toList());
    }

    private Order lock(UUID id, Set<Status> expected) {
        Order order = repository.lock(id).orElseThrow(() -> notFound(id));
        requireStatus(order, expected);
        return order;
    }

    private static void requireStatus(Order order, Set<Status> expected) {
        if (!expected.contains(order.status())) {
            throw new ResourceConflictException("Status " + order.number() + " sudah " + order.status()
                    + ". Muat ulang halaman");
        }
    }

    private static EntityNotFoundException notFound(UUID id) {
        return new EntityNotFoundException("Pesanan pembelian tidak ditemukan: " + id);
    }
}
