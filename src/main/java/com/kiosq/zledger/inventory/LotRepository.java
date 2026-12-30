package com.kiosq.zledger.inventory;

import com.kiosq.zledger.inventory.StockPort.Lot;
import com.kiosq.zledger.inventory.StockPort.Share;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * SQL batch, karantina, dan penarikan. Hanya dipakai di modul ini.
 */
@Repository
@RequiredArgsConstructor
class LotRepository {

    /** Batch yang ditarik atau lewat tanggal tidak boleh dijual. */
    private static final String BLOCKED = "(l.status = 'RECALLED' OR l.expires_on < :today)";

    record OnShelf(UUID lotId, String code, boolean recalled, boolean blocked, int onHand) {
    }

    record Sold(UUID orderId, UUID locationId, int quantity) {
    }

    record Place(UUID locationId, String sku) {
    }

    record LotMismatch(UUID locationId, String sku, long lotTotal, long onHand) {
    }

    private final JdbcClient jdbc;

    void create(String sku, String code, LocalDate expiresOn) {
        jdbc.sql("INSERT INTO stock_lots (sku, lot_code, expires_on) VALUES (?, ?, ?) ON CONFLICT DO NOTHING")
                .params(sku, code, expiresOn).update();
    }

    /** Dibagi dengan transaksi lain, tetapi penarikan batch ini menunggu sampai transaksi pemanggil selesai. */
    Lot share(String sku, String code, LocalDate today) {
        return jdbc.sql("SELECT l.*, " + BLOCKED + " AS blocked FROM stock_lots l WHERE sku = :sku AND lot_code = :code FOR SHARE")
                .param("sku", sku).param("code", code).param("today", today).query(LotRepository::lot).single();
    }

    List<Lot> find(Collection<UUID> ids, LocalDate today) {
        return jdbc.sql("SELECT l.*, " + BLOCKED + " AS blocked FROM stock_lots l WHERE id = ANY(:ids)")
                .param("ids", ids.toArray(UUID[]::new)).param("today", today).query(LotRepository::lot).list();
    }

    Optional<Lot> find(UUID id, LocalDate today) {
        return find(List.of(id), today).stream().findFirst();
    }

    /** Yang paling cepat kedaluwarsa lebih dulu. Pemanggil sudah mengunci saldo stoknya. */
    List<OnShelf> onShelf(UUID locationId, String sku, LocalDate today) {
        return jdbc.sql("SELECT l.id AS lot_id, l.lot_code AS code, l.status = 'RECALLED' AS recalled, "
                        + "coalesce(" + BLOCKED + ", FALSE) AS blocked, b.on_hand"
                        + "  FROM lot_balances b JOIN stock_lots l ON l.id = b.lot_id"
                        + " WHERE b.location_id = :location AND b.sku = :sku AND b.on_hand > 0"
                        + " ORDER BY l.expires_on NULLS LAST, l.created_at, l.id FOR SHARE OF l")
                .param("today", today).param("location", locationId).param("sku", sku).query(OnShelf.class).list();
    }

    void move(long movementId, UUID locationId, String sku, UUID lotId, int delta) {
        jdbc.sql("""
                INSERT INTO lot_balances (location_id, lot_id, sku, on_hand) VALUES (:location, :lot, :sku, 0)
                ON CONFLICT DO NOTHING
                """).param("location", locationId).param("lot", lotId).param("sku", sku).update();
        jdbc.sql("UPDATE lot_balances SET on_hand = on_hand + ? WHERE lot_id = ? AND location_id = ?")
                .params(delta, lotId, locationId).update();
        jdbc.sql("INSERT INTO stock_movement_lots (movement_id, lot_id, quantity) VALUES (?, ?, ?)")
                .params(movementId, lotId, delta).update();
    }

    List<Share> shares(long movementId) {
        return jdbc.sql("SELECT lot_id, abs(quantity) AS quantity FROM stock_movement_lots WHERE movement_id = ? ORDER BY lot_id")
                .param(movementId).query(Share.class).list();
    }

    /** Batch yang dibawa pembeli untuk satu baris pesanan, dikurangi yang sudah dikembalikan. */
    List<Share> withBuyer(UUID orderItemId, String sku) {
        return jdbc.sql("""
                SELECT ml.lot_id, -sum(ml.quantity)::int AS quantity
                  FROM stock_movements m JOIN stock_movement_lots ml ON ml.movement_id = m.id
                 WHERE m.source_type IN ('ORDER', 'ORDER_REFUND') AND m.source_line = ? AND m.sku = ?
                 GROUP BY ml.lot_id HAVING sum(ml.quantity) < 0 ORDER BY ml.lot_id
                """).params(orderItemId.toString(), sku).query(Share.class).list();
    }

    /** Tempat yang masih menyimpan batch terlarang di raknya. */
    List<Place> blockedPlaces(LocalDate today) {
        return jdbc.sql("SELECT DISTINCT b.location_id, b.sku FROM lot_balances b JOIN stock_lots l ON l.id = b.lot_id"
                        + " WHERE b.on_hand > 0 AND " + BLOCKED + " ORDER BY 1, 2")
                .param("today", today).query(Place.class).list();
    }

    void quarantine(UUID locationId, UUID lotId, String sku, int quantity, String reason) {
        jdbc.sql("""
                INSERT INTO quarantined_stock (location_id, lot_id, sku, quantity, reason) VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (lot_id, location_id) DO UPDATE
                   SET quantity = quarantined_stock.quantity + excluded.quantity, reason = excluded.reason,
                       removed_by = NULL, removed_at = NULL
                """).params(locationId, lotId, sku, quantity, reason).update();
    }

    /** @return false bila jumlahnya bukan lagi {@code quantity}, atau tidak ada yang dikarantina */
    boolean confirmRemoved(UUID locationId, UUID lotId, int quantity, String actor) {
        return jdbc.sql("""
                UPDATE quarantined_stock SET removed_by = coalesce(removed_by, ?), removed_at = coalesce(removed_at, now())
                 WHERE location_id = ? AND lot_id = ? AND quantity = ?
                """).params(actor, locationId, lotId, quantity).update() == 1;
    }

    List<Place> placesHolding(UUID lotId) {
        return jdbc.sql("SELECT location_id, sku FROM lot_balances WHERE lot_id = ? AND on_hand > 0 ORDER BY 1")
                .param(lotId).query(Place.class).list();
    }

    List<QuarantineResponse> quarantined(UUID locationId, boolean openOnly, int page, int size) {
        return jdbc.sql("""
                SELECT q.location_id, q.lot_id, l.lot_code, l.expires_on, q.sku, q.quantity, q.reason,
                       q.removed_by, q.removed_at, q.created_at
                  FROM quarantined_stock q JOIN stock_lots l ON l.id = q.lot_id
                 WHERE q.location_id = :location AND (NOT :open OR q.removed_at IS NULL)
                 ORDER BY q.removed_at IS NOT NULL, q.created_at DESC, q.lot_id LIMIT :size OFFSET :offset
                """).param("location", locationId).param("open", openOnly).param("size", size)
                .param("offset", (long) page * size)
                .query((rs, n) -> new QuarantineResponse(rs.getObject("location_id", UUID.class),
                        rs.getObject("lot_id", UUID.class), rs.getString("lot_code"), date(rs, "expires_on"),
                        rs.getString("sku"), rs.getString("sku"), rs.getInt("quantity"), rs.getString("reason"),
                        rs.getString("removed_by"), instant(rs, "removed_at"), instant(rs, "created_at"))).list();
    }

    long countQuarantined(UUID locationId, boolean openOnly) {
        return jdbc.sql("SELECT count(*) FROM quarantined_stock WHERE location_id = ? AND (NOT ? OR removed_at IS NULL)")
                .params(locationId, openOnly).query(Long.class).single();
    }

    /** Batch di satu lokasi, yang paling cepat kedaluwarsa lebih dulu. */
    List<LotStockResponse> stock(UUID locationId, Collection<String> skus, LocalDate before, LocalDate today,
                                 int page, int size) {
        return filteredStock("SELECT b.lot_id, l.lot_code, l.expires_on, l.status, b.sku, b.on_hand", locationId, skus,
                before, " ORDER BY l.expires_on NULLS LAST, b.sku, l.lot_code LIMIT :size OFFSET :offset")
                .param("size", size).param("offset", (long) page * size)
                .query((rs, n) -> {
                    LocalDate expires = date(rs, "expires_on");
                    boolean recalled = "RECALLED".equals(rs.getString("status"));
                    return new LotStockResponse(rs.getObject("lot_id", UUID.class), rs.getString("lot_code"), expires,
                            recalled ? "RECALLED" : expires != null && expires.isBefore(today) ? "EXPIRED" : "ACTIVE",
                            rs.getString("sku"), rs.getString("sku"), rs.getInt("on_hand"));
                }).list();
    }

    long countStock(UUID locationId, Collection<String> skus, LocalDate before) {
        return filteredStock("SELECT count(*)", locationId, skus, before, "").query(Long.class).single();
    }

    private JdbcClient.StatementSpec filteredStock(String select, UUID locationId, Collection<String> skus,
                                                   LocalDate before, String suffix) {
        String sql = select + " FROM lot_balances b JOIN stock_lots l ON l.id = b.lot_id"
                + " WHERE b.location_id = :location AND b.on_hand > 0"
                + (skus == null ? "" : " AND b.sku = ANY(:skus)")
                + (before == null ? "" : " AND l.expires_on <= :before") + suffix;
        JdbcClient.StatementSpec spec = jdbc.sql(sql).param("location", locationId);
        if (skus != null) {
            spec = spec.param("skus", skus.toArray(String[]::new));
        }
        return before == null ? spec : spec.param("before", before);
    }

    /** Batch yang kodenya memuat {@code q}, atau milik salah satu barang itu. Terbaru lebih dulu. */
    List<Lot> search(String like, Collection<String> skus, LocalDate today, int limit) {
        return jdbc.sql("SELECT l.*, " + BLOCKED + " AS blocked FROM stock_lots l"
                        + " WHERE lower(lot_code) LIKE :like OR sku = ANY(:skus) ORDER BY created_at DESC, id LIMIT :limit")
                .param("like", like).param("skus", skus.toArray(String[]::new)).param("today", today)
                .param("limit", limit).query(LotRepository::lot).list();
    }

    List<LotTraceResponse.Place> places(UUID lotId) {
        return jdbc.sql("""
                SELECT location_id, coalesce(b.on_hand, 0) AS on_hand, coalesce(q.quantity, 0) AS quarantined,
                       q.removed_at IS NOT NULL AS removed
                  FROM (SELECT * FROM lot_balances WHERE lot_id = :lot) b
                  FULL JOIN (SELECT * FROM quarantined_stock WHERE lot_id = :lot) q USING (location_id)
                 WHERE coalesce(b.on_hand, 0) + coalesce(q.quantity, 0) > 0 ORDER BY location_id
                """).param("lot", lotId).query((rs, n) -> new LotTraceResponse.Place(
                rs.getObject("location_id", UUID.class), "", rs.getInt("on_hand"), rs.getInt("quarantined"),
                rs.getBoolean("removed"))).list();
    }

    long received(UUID lotId) {
        return jdbc.sql("""
                SELECT coalesce(sum(ml.quantity), 0) FROM stock_movement_lots ml JOIN stock_movements m ON m.id = ml.movement_id
                 WHERE ml.lot_id = ? AND m.movement_type = 'RECEIPT'
                """).param(lotId).query(Long.class).single();
    }

    /** Pesanan yang masih membawa barang dari batch ini. */
    List<Sold> sales(UUID lotId, int limit) {
        return jdbc.sql("""
                SELECT r.order_id, r.location_id, -sum(ml.quantity)::int AS quantity
                  FROM stock_movement_lots ml
                  JOIN stock_movements m ON m.id = ml.movement_id AND m.source_type IN ('ORDER', 'ORDER_REFUND')
                  JOIN stock_reservations r ON r.order_item_id = m.source_line::uuid AND r.sku = m.sku
                 WHERE ml.lot_id = :lot
                 GROUP BY r.order_id, r.location_id HAVING sum(ml.quantity) < 0
                 ORDER BY r.order_id LIMIT :limit
                """).param("lot", lotId).param("limit", limit).query(Sold.class).list();
    }

    long sold(UUID lotId) {
        return jdbc.sql("""
                SELECT coalesce(-sum(ml.quantity), 0) FROM stock_movement_lots ml JOIN stock_movements m ON m.id = ml.movement_id
                 WHERE ml.lot_id = ? AND m.source_type IN ('ORDER', 'ORDER_REFUND')
                """).param(lotId).query(Long.class).single();
    }

    /** @return false bila batch ini sudah pernah ditarik */
    boolean recall(UUID lotId, String number, String reason, String actor) {
        jdbc.sql("UPDATE stock_lots SET status = 'RECALLED' WHERE id = ?").param(lotId).update();
        return jdbc.sql("""
                INSERT INTO recalls (recall_number, lot_id, reason, created_by) VALUES (?, ?, ?, ?)
                ON CONFLICT (lot_id) DO NOTHING
                """).params(number, lotId, reason, actor).update() == 1;
    }

    private static final String RECALLS = """
            SELECT r.*, l.sku, l.lot_code, l.expires_on,
                   (SELECT coalesce(sum(quantity), 0) FROM quarantined_stock q WHERE q.lot_id = r.lot_id) AS quarantined,
                   (SELECT coalesce(sum(on_hand), 0) FROM lot_balances b WHERE b.lot_id = r.lot_id) AS on_shelf,
                   (SELECT count(*) FROM quarantined_stock q WHERE q.lot_id = r.lot_id) AS places,
                   (SELECT count(*) FROM quarantined_stock q WHERE q.lot_id = r.lot_id AND removed_at IS NOT NULL) AS cleared
              FROM recalls r JOIN stock_lots l ON l.id = r.lot_id
            """;

    List<RecallResponse> recalls(int page, int size) {
        return jdbc.sql(RECALLS + " ORDER BY r.created_at DESC, r.id LIMIT ? OFFSET ?")
                .params(size, (long) page * size).query(LotRepository::recall).list();
    }

    Optional<RecallResponse> recallOf(UUID lotId) {
        return jdbc.sql(RECALLS + " WHERE r.lot_id = ?").param(lotId).query(LotRepository::recall).optional();
    }

    long countRecalls() {
        return jdbc.sql("SELECT count(*) FROM recalls").query(Long.class).single();
    }

    /** Jumlah batch tidak boleh melebihi stok, dan harus sama dengan jumlah pergerakannya. */
    List<LotMismatch> mismatches() {
        return jdbc.sql("""
                SELECT t.location_id, t.sku, t.total AS lot_total, coalesce(s.on_hand, 0) AS on_hand
                  FROM (SELECT location_id, sku, sum(on_hand) AS total FROM lot_balances GROUP BY location_id, sku) t
                  LEFT JOIN stock_balances s USING (location_id, sku)
                 WHERE t.total > coalesce(s.on_hand, 0)
                UNION
                SELECT location_id, sku, coalesce(b.on_hand, 0), coalesce(m.total, 0)
                  FROM lot_balances b
                  FULL JOIN (SELECT m.location_id, ml.lot_id, m.sku, sum(ml.quantity) AS total
                               FROM stock_movement_lots ml JOIN stock_movements m ON m.id = ml.movement_id
                              GROUP BY m.location_id, ml.lot_id, m.sku) m USING (location_id, lot_id, sku)
                 WHERE coalesce(b.on_hand, 0) <> coalesce(m.total, 0)
                 ORDER BY 1, 2
                """).query(LotMismatch.class).list();
    }

    private static Lot lot(ResultSet rs, int row) throws SQLException {
        return new Lot(rs.getObject("id", UUID.class), rs.getString("sku"), rs.getString("lot_code"),
                date(rs, "expires_on"), rs.getBoolean("blocked"));
    }

    private static RecallResponse recall(ResultSet rs, int row) throws SQLException {
        return new RecallResponse(rs.getObject("id", UUID.class), rs.getString("recall_number"),
                rs.getObject("lot_id", UUID.class), rs.getString("lot_code"), date(rs, "expires_on"),
                rs.getString("sku"), rs.getString("sku"), rs.getString("reason"), rs.getInt("quarantined"),
                rs.getInt("on_shelf"), rs.getInt("places"), rs.getInt("cleared"), rs.getString("created_by"),
                instant(rs, "created_at"));
    }

    private static LocalDate date(ResultSet rs, String column) throws SQLException {
        Date value = rs.getDate(column);
        return value == null ? null : value.toLocalDate();
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }
}
