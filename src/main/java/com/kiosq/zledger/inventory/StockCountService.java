package com.kiosq.zledger.inventory;

import com.kiosq.zledger.catalog.CatalogPort;
import com.kiosq.zledger.dto.LocationResponse;
import com.kiosq.zledger.dto.PageResponse;
import com.kiosq.zledger.infrastructure.Documents;
import com.kiosq.zledger.infrastructure.ResourceConflictException;
import com.kiosq.zledger.inventory.StockCountRepository.Count;
import com.kiosq.zledger.inventory.StockCountResponse.Status;
import com.kiosq.zledger.inventory.StockPort.Movement;
import com.kiosq.zledger.inventory.StockPort.MovementType;
import com.kiosq.zledger.service.LocationService;
import jakarta.persistence.EntityNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Opname: menghitung fisik, lalu mencatat selisihnya setelah disetujui orang lain.
 * <p>
 * Yang diposting adalah selisih saat barang dihitung, bukan hasil hitungannya. Penjualan antara hitungan dan
 * persetujuan jadi tidak tertimpa, dan toko tidak perlu tutup.
 */
@Service
@RequiredArgsConstructor
class StockCountService {

    private final StockCountRepository repository;
    private final StockRepository balances;
    private final StockService stock;
    private final CatalogPort catalog;
    private final LocationService locations;

    @Transactional
    public StockCountResponse open(UUID locationId, String actor) {
        locations.requireActive(locationId);
        UUID id = repository.open(Documents.number("OPN"), locationId, actor)
                .orElseThrow(() -> new ResourceConflictException("Lokasi ini masih punya opname yang belum selesai"));
        return get(id);
    }

    @Transactional(readOnly = true)
    public UUID locationOf(UUID id) {
        return find(id).locationId();
    }

    @Transactional(readOnly = true)
    public StockCountResponse get(UUID id) {
        Count count = find(id);
        List<StockCountRepository.Item> items = repository.items(id);
        Map<String, CatalogPort.Item> names = catalog.items(
                items.stream().map(StockCountRepository.Item::sku).toList());
        boolean blind = count.status() == Status.COUNTING;
        return view(count, locations.byId(List.of(count.locationId())), items.stream().map(item -> {
            CatalogPort.Item product = names.get(item.sku());
            return new StockCountResponse.Item(item.sku(), product == null ? item.sku() : product.name(),
                    product == null ? "" : product.unit(), item.counted(), blind ? null : item.system(),
                    item.countedBy(), item.countedAt());
        }).toList());
    }

    @Transactional(readOnly = true)
    public PageResponse<StockCountResponse> search(UUID locationId, Status status, int page, int size) {
        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), 100);
        List<Count> counts = repository.search(locationId, status, safePage, safeSize);
        Map<UUID, LocationResponse> places = locations.byId(
                counts.stream().map(Count::locationId).collect(Collectors.toSet()));
        return PageResponse.of(counts.stream().map(count -> view(count, places, List.of())).toList(),
                repository.count(locationId, status), safePage, safeSize);
    }

    /** Menghitung ulang barang yang sama mengganti hitungan sebelumnya, beserta stok tercatatnya. */
    @Transactional
    public StockCountResponse record(UUID id, StockCountRequest.Line line, String actor) {
        Count count = lock(id, Status.COUNTING);
        CatalogPort.Item item = catalog.items(List.of(line.sku())).get(line.sku());
        if (item == null || item.bundle()) {
            throw new IllegalArgumentException("Opname hanya untuk barang satuan yang ada di katalog: " + line.sku());
        }
        // Saldo dikunci, jadi pergerakan yang sedang berjalan tidak terbaca separuh.
        int system = balances.lock(count.locationId(), line.sku()).onHand();
        repository.saveLine(id, line.sku(), system, line.counted(), actor);
        return get(id);
    }

    @Transactional
    public StockCountResponse submit(UUID id, String actor) {
        Count count = lock(id, Status.COUNTING);
        if (count.counted() == 0) {
            throw new IllegalArgumentException("Belum ada barang yang dihitung");
        }
        repository.submit(id, actor);
        if (count.differences() == 0) {
            repository.decide(id, Status.APPROVED, StockService.SYSTEM, "Tidak ada selisih");
        }
        return get(id);
    }

    @Transactional
    public StockCountResponse approve(UUID id, String note, String actor) {
        Count count = lock(id, Status.SUBMITTED);
        List<StockCountRepository.Item> items = repository.items(id);
        if (actor.equals(count.submittedBy()) || items.stream().anyMatch(item -> actor.equals(item.countedBy()))) {
            throw new ResourceConflictException("Opname harus disetujui orang yang tidak ikut menghitung");
        }
        stock.post(items.stream().filter(item -> item.counted() != item.system())
                .map(item -> new Movement(count.locationId(), item.sku(), MovementType.ADJUSTMENT,
                        item.counted() - item.system(), "COUNT", id.toString(), item.sku(), actor)).toList());
        repository.decide(id, Status.APPROVED, actor, Documents.blankToNull(note));
        return get(id);
    }

    @Transactional
    public StockCountResponse reject(UUID id, String note, String actor) {
        lock(id, Status.SUBMITTED);
        String reason = Documents.blankToNull(note);
        if (reason == null) {
            throw new IllegalArgumentException("Tulis alasan penolakan supaya petugas tahu apa yang dihitung ulang");
        }
        repository.decide(id, Status.REJECTED, actor, reason);
        return get(id);
    }

    @Transactional
    public StockCountResponse cancel(UUID id, String actor) {
        lock(id, Status.COUNTING);
        repository.decide(id, Status.CANCELLED, actor, null);
        return get(id);
    }

    private Count lock(UUID id, Status expected) {
        Count count = repository.lock(id).orElseThrow(() -> notFound(id));
        if (count.status() != expected) {
            throw new ResourceConflictException("Opname " + count.number() + " sudah berubah status. Muat ulang halaman");
        }
        return count;
    }

    private Count find(UUID id) {
        return repository.find(id).orElseThrow(() -> notFound(id));
    }

    private static EntityNotFoundException notFound(UUID id) {
        return new EntityNotFoundException("Opname tidak ditemukan: " + id);
    }

    private static StockCountResponse view(Count count, Map<UUID, LocationResponse> places,
                                           List<StockCountResponse.Item> items) {
        LocationResponse place = places.get(count.locationId());
        return new StockCountResponse(count.id(), count.number(), count.locationId(),
                place == null ? "" : place.name(), count.status(), count.counted(),
                count.status() == Status.COUNTING ? null : count.differences(), count.createdBy(),
                count.submittedBy(), count.submittedAt(), count.decidedBy(), count.decidedAt(), count.note(),
                count.createdAt(), items);
    }
}
