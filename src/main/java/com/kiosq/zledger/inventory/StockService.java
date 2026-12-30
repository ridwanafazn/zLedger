package com.kiosq.zledger.inventory;

import com.kiosq.zledger.catalog.CatalogItems;
import com.kiosq.zledger.domain.events.StockMovedEvent;
import com.kiosq.zledger.dto.PageResponse;
import com.kiosq.zledger.infrastructure.Documents;
import com.kiosq.zledger.infrastructure.ResourceConflictException;
import com.kiosq.zledger.infrastructure.outbox.OutboxService;
import com.kiosq.zledger.service.LocationPort;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Ledger stok: setiap perubahan dicatat sebagai pergerakan permanen dalam transaksi yang sama dengan saldonya.
 */
@Service
@RequiredArgsConstructor
class StockService implements StockPort {

    static final String SYSTEM = "sistem";
    private static final int SHOWN = 20;

    /** Urutan kunci stok (ADR-008). UUID dibandingkan sebagai teks, sama dengan urutan di PostgreSQL. */
    private static final Comparator<Movement> LOCK_ORDER =
            Comparator.comparing((Movement m) -> m.locationId().toString()).thenComparing(Movement::sku);

    private final StockRepository repository;
    private final LotRepository lots;
    private final OutboxService outbox;
    private final CatalogItems catalog;
    private final LocationPort locations;
    /** Membaca seluruh tabel stok, jadi tidak boleh bertumpuk. */
    private final AtomicBoolean reconciling = new AtomicBoolean();

    @Override
    @Transactional
    public List<Posted> post(List<Movement> movements) {
        return movements.stream().sorted(LOCK_ORDER).map(this::post).toList();
    }

    private Posted post(Movement movement) {
        return post(movement, null);
    }

    /** @param returning batch asal barang yang kembali; {@code null} bila batch-nya sudah ada di {@code movement} */
    private Posted post(Movement movement, List<Share> returning) {
        // Saldo dikunci lebih dulu, jadi baris yang sama tidak bisa dicatat dua permintaan sekaligus.
        StockRepository.Balance balance = repository.lock(movement.locationId(), movement.sku());
        Optional<StockRepository.Recorded> recorded = repository.recorded(movement);
        if (recorded.isPresent()) {
            StockRepository.Recorded earlier = recorded.get();
            if (earlier.delta() != movement.delta() || !earlier.type().equals(movement.type().name())) {
                throw new ResourceConflictException("Pergerakan stok " + movement.sku()
                        + " untuk dokumen ini sudah dicatat dengan jumlah " + earlier.delta());
            }
            return new Posted(movement.locationId(), movement.sku(), earlier.balanceAfter(),
                    lots.shares(earlier.id()), true);
        }
        int after = Math.addExact(balance.onHand(), movement.delta());
        if (after < balance.reserved()) {
            throw new InsufficientStockException(movement.sku(), balance.available());
        }
        boolean incoming = movement.delta() > 0;
        List<Share> shares;
        Map<UUID, Integer> missed = Map.of();
        if (returning != null) {
            shares = returning;
        } else if (incoming || movement.lotId() != null) {
            shares = List.of(new Share(movement.lotId(), Math.abs(movement.delta())));
        } else {
            List<LotRepository.OnShelf> shelf =
                    lots.onShelf(movement.locationId(), movement.sku(), Documents.today());
            missed = missed(shelf, balance.onHand());
            shares = pick(movement, balance.onHand(), subtract(shelf, missed));
        }
        long id = repository.record(movement, after);
        missed = new HashMap<>(missed);
        for (Share share : shares) {
            if (share.lotId() != null) {
                missed.merge(share.lotId(), incoming ? -share.quantity() : share.quantity(), Integer::sum);
            }
        }
        missed.forEach((lotId, out) -> lots.move(id, movement.locationId(), movement.sku(), lotId, -out));
        outbox.enqueue(StockMovedEvent.TOPIC, "STOCK", movement.locationId() + ":" + movement.sku(), StockMovedEvent.TYPE,
                new StockMovedEvent(id, movement.locationId(), movement.sku(), movement.type().name(), movement.delta(), after,
                        Instant.now()));
        if (incoming) {
            sweep(movement.locationId(), movement.sku());
        }
        return new Posted(movement.locationId(), movement.sku(), after, shares, false);
    }

    /**
     * Versi sebelum F4 menjual tanpa mencatat batch. Bila aplikasi pernah di-rollback, jumlah batch bisa melebihi stok;
     * kelebihannya dianggap sudah terjual menurut urutan yang sama, dan dicatat bersama pergerakan berikutnya.
     */
    private static Map<UUID, Integer> missed(List<LotRepository.OnShelf> shelf, int onHand) {
        int excess = shelf.stream().mapToInt(LotRepository.OnShelf::onHand).sum() - onHand;
        Map<UUID, Integer> missed = new HashMap<>();
        for (LotRepository.OnShelf lot : shelf) {
            int gone = Math.min(excess, lot.onHand());
            if (gone > 0) {
                missed.put(lot.lotId(), gone);
                excess -= gone;
            }
        }
        return missed;
    }

    private static List<LotRepository.OnShelf> subtract(List<LotRepository.OnShelf> shelf, Map<UUID, Integer> gone) {
        return shelf.stream().map(lot -> new LotRepository.OnShelf(lot.lotId(), lot.code(), lot.recalled(),
                lot.blocked(), lot.onHand() - gone.getOrDefault(lot.lotId(), 0))).toList();
    }

    /**
     * Memilih batch untuk barang keluar: stok tanpa batch lebih dulu karena paling lama, lalu yang paling cepat
     * kedaluwarsa. Batch yang ditarik atau kedaluwarsa hanya boleh keluar sebagai penyesuaian opname.
     */
    private List<Share> pick(Movement movement, int onHand, List<LotRepository.OnShelf> shelf) {
        List<LotRepository.OnShelf> usable = new ArrayList<>(shelf.stream().filter(lot -> !lot.blocked()).toList());
        List<LotRepository.OnShelf> blocked = shelf.stream().filter(LotRepository.OnShelf::blocked).toList();
        if (movement.type() == MovementType.ADJUSTMENT) {
            usable.addAll(blocked);
        }
        int left = -movement.delta();
        List<Share> shares = new ArrayList<>();
        int unknown = Math.min(left, onHand - shelf.stream().mapToInt(LotRepository.OnShelf::onHand).sum());
        if (unknown > 0) {
            shares.add(new Share(null, unknown));
            left -= unknown;
        }
        for (LotRepository.OnShelf lot : usable) {
            int taken = Math.min(left, lot.onHand());
            if (taken > 0) {
                shares.add(new Share(lot.lotId(), taken));
                left -= taken;
            }
        }
        if (left > 0) {
            throw new ResourceConflictException("Batch " + blocked.stream().map(LotRepository.OnShelf::code)
                    .collect(Collectors.joining(", ")) + " dari " + movement.sku()
                    + " ditarik atau kedaluwarsa dan tidak boleh keluar. Kurang " + left + " barang");
        }
        return shares;
    }

    /**
     * Mengeluarkan batch terlarang dari stok, sebanyak yang belum dipesan. Sisanya menyusul setiap kali reservasi lepas
     * atau stok bertambah, jadi selama masih ada yang tertahan tidak ada stok yang bisa dijual.
     */
    @Transactional
    public int sweep(UUID locationId, String sku) {
        // Saldo sebelum batch, sama dengan semua pergerakan lain.
        StockRepository.Balance balance = repository.lock(locationId, sku);
        int free = balance.available();
        int moved = 0;
        for (LotRepository.OnShelf lot : lots.onShelf(locationId, sku, Documents.today())) {
            int quantity = lot.blocked() ? Math.min(lot.onHand(), free - moved) : 0;
            if (quantity > 0) {
                MovementType type = lot.recalled() ? MovementType.RECALL : MovementType.EXPIRED;
                post(new Movement(locationId, sku, type, -quantity, "QUARANTINE", lot.lotId().toString(),
                        UUID.randomUUID().toString(), SYSTEM, lot.lotId()));
                lots.quarantine(locationId, lot.lotId(), sku, quantity, type.name());
                moved += quantity;
            }
        }
        return moved;
    }

    @Override
    @Transactional
    public Lot lot(String sku, String code, LocalDate expiresOn) {
        lots.create(sku, code, expiresOn);
        Lot lot = lots.share(sku, code, Documents.today());
        if (!Objects.equals(lot.expiresOn(), expiresOn)) {
            throw new ResourceConflictException("Batch " + code + " dari " + sku + " sudah tercatat "
                    + (lot.expiresOn() == null ? "tanpa tanggal kedaluwarsa" : "kedaluwarsa " + lot.expiresOn()));
        }
        if (lot.blocked()) {
            throw new ResourceConflictException("Batch " + code + " dari " + sku + " ditarik atau sudah kedaluwarsa");
        }
        return lot;
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, Lot> lots(Collection<UUID> ids) {
        return ids.isEmpty() ? Map.of() : lots.find(ids, Documents.today()).stream()
                .collect(Collectors.toMap(Lot::id, Function.identity()));
    }

    /** Mengirim ulang isian yang sama aman; jumlah yang berbeda ditolak. */
    @Transactional
    public List<Posted> open(StockOpeningRequest request, String actor) {
        locations.requireActive(request.locationId());
        List<String> skus = request.items().stream().map(StockOpeningRequest.Line::sku).toList();
        Map<String, CatalogItems.Item> items = catalog.items(skus);
        for (String sku : skus) {
            if (!items.containsKey(sku) || items.get(sku).bundle()) {
                throw new IllegalArgumentException("Stok hanya untuk barang satuan yang ada di katalog: " + sku);
            }
        }
        if (items.size() != skus.size()) {
            throw new IllegalArgumentException("Satu barang hanya boleh satu baris");
        }
        String source = request.locationId().toString();
        return post(request.items().stream().map(line -> new Movement(request.locationId(), line.sku(),
                MovementType.INITIAL, line.quantity(), "OPENING", source, line.sku(), actor)).toList());
    }

    /** Dibatasi 5 detik, supaya pasti selesai sebelum saga yang tidak menerima jawabannya mulai membatalkan. */
    @Override
    @Transactional(timeout = 5)
    public void reserve(UUID orderId, UUID locationId, List<Need> needs) {
        if (!repository.reservations(orderId).isEmpty()) {
            return;
        }
        for (Need need : needs.stream().sorted(Comparator.comparing(Need::sku)).toList()) {
            if (!repository.hold(locationId, need.sku(), need.quantity())) {
                throw new InsufficientStockException(need.sku(),
                        available(locationId, List.of(need.sku())).getOrDefault(need.sku(), 0));
            }
            repository.addReservation(orderId, locationId, need);
        }
    }

    @Override
    @Transactional
    public void commit(UUID orderId) {
        repository.commitReservations(orderId);
    }

    @Override
    @Transactional
    public void uncommit(UUID orderId) {
        repository.uncommitReservations(orderId);
    }

    @Override
    @Transactional
    public void release(UUID orderId) {
        repository.reservations(orderId).forEach(reservation -> release(reservation, reservation.open()));
    }

    @Override
    @Transactional
    public void releasePortions(UUID orderId, String sourceId, List<Portion> portions) {
        if (repository.firstTime("RELEASE_PORTIONS", sourceId)) {
            forEachPortion(orderId, portions, this::release);
        }
    }

    private void release(StockRepository.Reservation reservation, int quantity) {
        if (quantity > 0) {
            repository.unhold(reservation.locationId(), reservation.sku(), quantity);
            repository.releaseReservation(reservation.id(), quantity);
            sweep(reservation.locationId(), reservation.sku());
        }
    }

    @Override
    @Transactional
    public void fulfil(UUID orderId, String actor) {
        for (StockRepository.Reservation reservation : repository.reservations(orderId)) {
            if (reservation.open() > 0) {
                repository.unhold(reservation.locationId(), reservation.sku(), reservation.open());
                post(new Movement(reservation.locationId(), reservation.sku(), MovementType.SALE, -reservation.open(),
                        "ORDER", orderId.toString(), reservation.orderItemId().toString(), actor));
            }
        }
        repository.fulfilReservations(orderId);
    }

    @Override
    @Transactional
    public void takeBack(UUID orderId, String sourceId, List<Portion> portions, String actor) {
        forEachPortion(orderId, portions, (reservation, quantity) -> post(new Movement(reservation.locationId(),
                        reservation.sku(), MovementType.RETURN, quantity, "ORDER_REFUND", sourceId,
                        reservation.orderItemId().toString(), actor),
                sameLots(reservation.orderItemId(), reservation.sku(), quantity)));
    }

    /** Barang yang kembali masuk ke batch asalnya, supaya penarikan batch itu tetap menemukannya. */
    private List<Share> sameLots(UUID orderItemId, String sku, int quantity) {
        List<Share> shares = new ArrayList<>();
        int left = quantity;
        for (Share sold : lots.withBuyer(orderItemId, sku)) {
            int taken = Math.min(left, sold.quantity());
            if (taken > 0) {
                shares.add(new Share(sold.lotId(), taken));
                left -= taken;
            }
        }
        return shares;
    }

    /** Satu paket dengan dua telur berarti dua telur untuk setiap paket yang dikembalikan. */
    private void forEachPortion(UUID orderId, List<Portion> portions,
                                BiConsumer<StockRepository.Reservation, Integer> action) {
        Map<UUID, Portion> byItem = portions.stream()
                .collect(Collectors.toMap(Portion::orderItemId, Function.identity()));
        for (StockRepository.Reservation reservation : repository.reservations(orderId)) {
            Portion portion = byItem.get(reservation.orderItemId());
            if (portion != null) {
                action.accept(reservation, reservation.quantity() / portion.whole() * portion.part());
            }
        }
    }

    @Override
    @Transactional(readOnly = true)
    public Set<String> assortment(UUID locationId) {
        return repository.assortment(locationId);
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, Map<String, Integer>> available(Collection<String> skus) {
        Map<UUID, Map<String, Integer>> result = new HashMap<>();
        for (StockRepository.Balance balance : repository.balances(null, skus)) {
            result.computeIfAbsent(balance.locationId(), id -> new HashMap<>())
                    .put(balance.sku(), balance.available());
        }
        return result;
    }

    @Override
    @Transactional(readOnly = true)
    public Map<String, Integer> available(UUID locationId, Collection<String> skus) {
        return repository.balances(locationId, skus).stream()
                .collect(Collectors.toMap(StockRepository.Balance::sku, StockRepository.Balance::available));
    }

    @Transactional(readOnly = true)
    public PageResponse<StockResponse> list(UUID locationId, String q, boolean low, int page, int size) {
        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), 100);
        Set<String> matching = q == null || q.isBlank() ? null : catalog.matching(q);
        Integer atMost = low ? LOW : null;
        List<StockRepository.Balance> balances = repository.page(locationId, matching, atMost, safePage, safeSize);
        Map<String, CatalogItems.Item> items = catalog.items(
                balances.stream().map(StockRepository.Balance::sku).toList());
        List<StockResponse> content = balances.stream().map(balance -> {
            CatalogItems.Item item = items.get(balance.sku());
            return new StockResponse(balance.sku(), item == null ? balance.sku() : item.name(),
                    item == null ? "" : item.unit(), balance.onHand(), balance.reserved(), balance.available());
        }).toList();
        return PageResponse.of(content, repository.count(locationId, matching, atMost), safePage, safeSize);
    }

    @Transactional(readOnly = true)
    public PageResponse<StockMovementResponse> movements(UUID locationId, String sku, int page, int size) {
        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), 100);
        return PageResponse.of(repository.movements(locationId, sku, safePage, safeSize),
                repository.countMovements(locationId, sku), safePage, safeSize);
    }

    /** Satu snapshot untuk semua pembacaan (Oracle tidak punya REPEATABLE READ), supaya penjualan yang sedang berjalan tidak terbaca sebagai selisih. */
    @Transactional(readOnly = true, isolation = Isolation.SERIALIZABLE)
    public StockReconciliationResponse reconcile() {
        if (!reconciling.compareAndSet(false, true)) {
            throw new ResourceConflictException("Pemeriksaan stok sedang berjalan, coba lagi sebentar");
        }
        try {
            long started = System.nanoTime();
            StockRepository.Totals totals = repository.totals();
            List<StockRepository.Mismatch> mismatches = repository.mismatches();
            List<StockRepository.ReservedMismatch> held = repository.reservedMismatches();
            List<LotRepository.LotMismatch> byLot = lots.mismatches();
            List<String> unknown = unknownReferences();
            boolean balanced = mismatches.isEmpty() && byLot.isEmpty() && held.isEmpty() && unknown.isEmpty();
            return new StockReconciliationResponse(balanced ? "BALANCED" : "DISCREPANCY",
                    totals.balances(), totals.movements(), mismatches.size() + held.size() + byLot.size(),
                    mismatches.stream().limit(SHOWN).map(m -> new StockReconciliationResponse.Discrepancy(
                            m.locationId(), m.sku(), m.onHand(), m.movementTotal())).toList(),
                    held.stream().limit(SHOWN).map(m -> new StockReconciliationResponse.ReservedDiscrepancy(
                            m.locationId(), m.sku(), m.reserved(), m.reservedByOrders())).toList(),
                    byLot.stream().limit(SHOWN).map(m -> new StockReconciliationResponse.LotDiscrepancy(
                            m.locationId(), m.sku(), m.lotTotal(), m.onHand())).toList(),
                    unknown.stream().limit(SHOWN).toList(),
                    (System.nanoTime() - started) / 1_000_000, Instant.now());
        } finally {
            reconciling.set(false);
        }
    }

    /** Tanpa foreign key antar modul, rujukan yang salah hanya ketahuan di sini. */
    private List<String> unknownReferences() {
        Set<String> skus = new TreeSet<>(repository.skus());
        skus.removeAll(catalog.items(skus).keySet());
        List<String> unknown = new ArrayList<>(skus);
        Set<UUID> places = repository.locations();
        places.removeAll(locations.byId(places).keySet());
        places.forEach(id -> unknown.add(id.toString()));
        return unknown;
    }
}
