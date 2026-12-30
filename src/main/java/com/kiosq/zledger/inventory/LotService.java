package com.kiosq.zledger.inventory;

import com.kiosq.zledger.catalog.CatalogItems;
import com.kiosq.zledger.dto.LocationResponse;
import com.kiosq.zledger.dto.PageResponse;
import com.kiosq.zledger.infrastructure.Documents;
import com.kiosq.zledger.infrastructure.ResourceConflictException;
import com.kiosq.zledger.service.LocationPort;
import jakarta.persistence.EntityNotFoundException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * Batch: mencari, melacak, menarik, dan memisahkan yang tidak boleh dijual.
 */
@Service
@RequiredArgsConstructor
@Slf4j
class LotService {

    private static final int SEARCH_LIMIT = 50;
    private static final int SALES_LIMIT = 100;

    private final LotRepository repository;
    private final StockService stock;
    private final CatalogItems catalog;
    private final LocationPort locations;
    private final StockPort.Transit transit;
    private final OrderStock.OrderNumbers orders;
    private final TransactionTemplate transaction;

    /**
     * Menarik satu batch. Tandanya di-commit lebih dulu, jadi sejak itu tidak ada transaksi yang bisa mengeluarkannya;
     * setelah itu stoknya dipisahkan satu lokasi per transaksi. Memanggil lagi aman dan melanjutkan yang tersisa.
     */
    RecallResponse recall(RecallRequest request, String actor) {
        UUID lotId = request.lotId();
        find(lotId);
        boolean created = Boolean.TRUE.equals(transaction.execute(status ->
                repository.recall(lotId, Documents.number("TRK"), request.reason().trim(), actor)));
        if (created) {
            log.info("Batch {} ditarik oleh {}", lotId, actor);
        }
        sweep(repository.placesHolding(lotId));
        return named(List.of(repository.recallOf(lotId).orElseThrow()), RecallResponse::sku, RecallResponse::named)
                .getFirst();
    }

    /** Batch kedaluwarsa hari ini dan sisa yang tadinya tertahan pesanan. */
    int sweepBlocked() {
        return sweep(repository.blockedPlaces(Documents.today()));
    }

    private int sweep(List<LotRepository.Place> places) {
        int moved = 0;
        for (LotRepository.Place place : places) {
            try {
                moved += stock.sweep(place.locationId(), place.sku());
            } catch (RuntimeException ex) {
                // Batch-nya sudah terkunci dari penjualan; pemisahannya dicoba lagi oleh job.
                log.error("Batch terlarang {} di {} gagal dipisahkan", place.sku(), place.locationId(), ex);
            }
        }
        return moved;
    }

    @Transactional(readOnly = true)
    public LotTraceResponse trace(UUID lotId) {
        StockPort.Lot lot = find(lotId);
        List<LotTraceResponse.Place> places = repository.places(lotId);
        List<StockPort.Transit.Load> loads = transit.carrying(lotId);
        List<LotRepository.Sold> sales = repository.sales(lotId, SALES_LIMIT);
        Set<UUID> ids = new HashSet<>();
        places.forEach(place -> ids.add(place.locationId()));
        loads.forEach(load -> ids.addAll(List.of(load.fromId(), load.toId())));
        sales.forEach(sale -> ids.add(sale.locationId()));
        Map<UUID, LocationResponse> byId = locations.byId(ids);
        Function<UUID, String> place = id -> byId.containsKey(id) ? byId.get(id).name() : "";
        Map<UUID, String> numbers = orders.numbers(sales.stream().map(LotRepository.Sold::orderId).toList());
        String name = name(lot.sku());
        return new LotTraceResponse(lotId, lot.code(), lot.expiresOn(), lot.sku(), name, repository.received(lotId),
                repository.sold(lotId),
                places.stream().map(p -> new LotTraceResponse.Place(p.locationId(), place.apply(p.locationId()),
                        p.onHand(), p.quarantined(), p.removed())).toList(),
                loads.stream().map(load -> new LotTraceResponse.Moving(load.transferId(), load.transferNumber(),
                        place.apply(load.fromId()), place.apply(load.toId()), load.quantity())).toList(),
                sales.stream().map(sale -> new LotTraceResponse.Sale(sale.orderId(),
                        numbers.getOrDefault(sale.orderId(), ""), place.apply(sale.locationId()),
                        sale.quantity())).toList(),
                repository.recallOf(lotId).map(recall -> recall.named(name)).orElse(null));
    }

    @Transactional(readOnly = true)
    public List<LotResponse> search(String q) {
        String term = q == null ? "" : q.trim();
        String like = "%" + term.toLowerCase().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
        List<StockPort.Lot> found = repository.search(like, term.isEmpty() ? Set.of() : catalog.matching(term),
                Documents.today(), SEARCH_LIMIT);
        Map<String, CatalogItems.Item> items = catalog.items(found.stream().map(StockPort.Lot::sku).distinct().toList());
        return found.stream().map(lot -> new LotResponse(lot.id(), lot.code(), lot.expiresOn(), lot.sku(),
                items.containsKey(lot.sku()) ? items.get(lot.sku()).name() : lot.sku(), lot.blocked())).toList();
    }

    /** @param expiringDays hanya batch yang kedaluwarsa dalam sekian hari; {@code null} berarti semua */
    @Transactional(readOnly = true)
    public PageResponse<LotStockResponse> stock(UUID locationId, String q, Integer expiringDays, int page, int size) {
        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), 100);
        LocalDate today = Documents.today();
        LocalDate before = expiringDays == null ? null : today.plusDays(Math.min(Math.max(expiringDays, 0), 3650));
        Collection<String> skus = q == null || q.isBlank() ? null : catalog.matching(q);
        return PageResponse.of(named(repository.stock(locationId, skus, before, today, safePage, safeSize),
                        LotStockResponse::sku, LotStockResponse::named),
                repository.countStock(locationId, skus, before), safePage, safeSize);
    }

    @Transactional(readOnly = true)
    public PageResponse<QuarantineResponse> quarantined(UUID locationId, boolean openOnly, int page, int size) {
        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), 100);
        return PageResponse.of(named(repository.quarantined(locationId, openOnly, safePage, safeSize),
                        QuarantineResponse::sku, QuarantineResponse::named),
                repository.countQuarantined(locationId, openOnly), safePage, safeSize);
    }

    /**
     * Petugas menyatakan raknya sudah bersih dari batch ini.
     *
     * @param quantity jumlah yang ia lihat di layar; ditolak bila sejak itu bertambah
     */
    @Transactional
    public void confirmRemoved(UUID locationId, UUID lotId, int quantity, String actor) {
        if (!repository.confirmRemoved(locationId, lotId, quantity, actor)) {
            throw new ResourceConflictException(
                    "Jumlah yang harus diambil sudah berubah. Muat ulang lalu periksa rak lagi");
        }
    }

    @Transactional(readOnly = true)
    public PageResponse<RecallResponse> recalls(int page, int size) {
        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), 100);
        return PageResponse.of(named(repository.recalls(safePage, safeSize), RecallResponse::sku, RecallResponse::named),
                repository.countRecalls(), safePage, safeSize);
    }

    private StockPort.Lot find(UUID lotId) {
        return repository.find(lotId, Documents.today())
                .orElseThrow(() -> new EntityNotFoundException("Batch tidak ditemukan: " + lotId));
    }

    private String name(String sku) {
        CatalogItems.Item item = catalog.items(List.of(sku)).get(sku);
        return item == null ? sku : item.name();
    }

    private <T> List<T> named(List<T> rows, Function<T, String> sku, BiFunction<T, String, T> name) {
        Map<String, CatalogItems.Item> items = catalog.items(rows.stream().map(sku).distinct().toList());
        return rows.stream().map(row -> {
            CatalogItems.Item item = items.get(sku.apply(row));
            return item == null ? row : name.apply(row, item.name());
        }).toList();
    }
}
