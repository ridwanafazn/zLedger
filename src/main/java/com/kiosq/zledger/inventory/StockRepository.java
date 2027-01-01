package com.kiosq.zledger.inventory;

import com.kiosq.zledger.infrastructure.db.Dialect;
import com.kiosq.zledger.inventory.StockPort.Movement;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * SQL ledger stok. Hanya dipakai di modul ini.
 */
@Repository
@RequiredArgsConstructor
class StockRepository {

    record Balance(UUID locationId, String sku, int onHand, int reserved) {
        int available() {
            return onHand - reserved;
        }
    }

    record Recorded(long id, String type, int delta, int balanceAfter) {
    }

    record Reservation(UUID id, UUID orderItemId, UUID locationId, String sku, int quantity, int released,
                       String status) {
        /** Yang masih ditahan. Sesudah diserahkan atau dilepas tidak ada lagi, jadi langkah yang diulang tidak berbuat apa-apa. */
        int open() {
            return "FULFILLED".equals(status) ? 0 : quantity - released;
        }
    }

    record ReservedMismatch(UUID locationId, String sku, long reserved, long reservedByOrders) {
    }

    record Totals(long balances, long movements) {
    }

    record Mismatch(UUID locationId, String sku, long onHand, long movementTotal) {
    }

    private final JdbcClient jdbc;
    private final Dialect dialect;

    Balance lock(UUID locationId, String sku) {
        dialect.insertIfAbsent("stock_balances", "pk_stock_balances", "location_id, sku", locationId, sku);
        return jdbc.sql("""
                SELECT location_id, sku, on_hand, reserved FROM stock_balances
                 WHERE location_id = ? AND sku = ? FOR UPDATE
                """).params(locationId, sku).query(Balance.class).single();
    }

    Optional<Recorded> recorded(Movement m) {
        return jdbc.sql("""
                SELECT id, movement_type AS type, quantity_delta AS delta, balance_after FROM stock_movements
                 WHERE source_type = :sourceType AND source_id = :sourceId AND source_line = :sourceLine
                   AND location_id = :locationId AND sku = :sku
                """).paramSource(m).query(Recorded.class).optional();
    }

    long record(Movement m, int balanceAfter) {
        jdbc.sql("UPDATE stock_balances SET on_hand = ?, updated_at = CURRENT_TIMESTAMP WHERE location_id = ? AND sku = ?")
                .params(balanceAfter, m.locationId(), m.sku()).update();
        KeyHolder id = new GeneratedKeyHolder();
        jdbc.sql("""
                INSERT INTO stock_movements (location_id, sku, movement_type, quantity_delta, balance_after,
                                             source_type, source_id, source_line, actor)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """).params(m.locationId(), m.sku(), m.type().name(), m.delta(), balanceAfter,
                m.sourceType(), m.sourceId(), m.sourceLine(), m.actor()).update(id, "id");
        return Objects.requireNonNull(id.getKey()).longValue();
    }

    /** @return false bila stok yang bisa dijual kurang, atau barang tidak dijual di lokasi ini */
    boolean hold(UUID locationId, String sku, int quantity) {
        return jdbc.sql("""
                UPDATE stock_balances SET reserved = reserved + :quantity, updated_at = CURRENT_TIMESTAMP
                 WHERE location_id = :location AND sku = :sku AND on_hand - reserved >= :quantity
                """).param("quantity", quantity).param("location", locationId).param("sku", sku).update() == 1;
    }

    void unhold(UUID locationId, String sku, int quantity) {
        jdbc.sql("""
                UPDATE stock_balances SET reserved = reserved - ?, updated_at = CURRENT_TIMESTAMP
                 WHERE location_id = ? AND sku = ?
                """).params(quantity, locationId, sku).update();
    }

    void addReservation(UUID orderId, UUID locationId, StockPort.Need need) {
        jdbc.sql("""
                INSERT INTO stock_reservations (id, order_id, order_item_id, location_id, sku, quantity)
                VALUES (?, ?, ?, ?, ?, ?)
                """).params(UUID.randomUUID(), orderId, need.orderItemId(), locationId, need.sku(), need.quantity()).update();
    }

    /** Dikunci, supaya langkah yang dikirim ulang untuk pesanan yang sama antre. Menurut urutan kunci stok. */
    List<Reservation> reservations(UUID orderId) {
        return jdbc.sql("""
                SELECT id, order_item_id, location_id, sku, quantity, released_quantity AS released, status
                  FROM stock_reservations WHERE order_id = ? FOR UPDATE
                """).param(orderId).query(Reservation.class).list().stream()
                .sorted(Comparator.comparing(Reservation::sku).thenComparing(r -> r.orderItemId().toString())).toList();
    }

    void commitReservations(UUID orderId) {
        jdbc.sql("""
                UPDATE stock_reservations SET status = 'COMMITTED', updated_at = CURRENT_TIMESTAMP
                 WHERE order_id = ? AND status = 'ACTIVE'
                """).param(orderId).update();
    }

    void uncommitReservations(UUID orderId) {
        jdbc.sql("""
                UPDATE stock_reservations SET status = 'ACTIVE', updated_at = CURRENT_TIMESTAMP
                 WHERE order_id = ? AND status = 'COMMITTED'
                """).param(orderId).update();
    }

    /** @return false bila pekerjaan ini sudah pernah selesai */
    boolean firstTime(String operation, String sourceId) {
        return dialect.insertIfAbsent("stock_operations", "pk_stock_operations", "operation, source_id",
                operation, sourceId) == 1;
    }

    void releaseReservation(UUID id, int quantity) {
        jdbc.sql("""
                UPDATE stock_reservations
                   SET released_quantity = released_quantity + :quantity, updated_at = CURRENT_TIMESTAMP,
                       status = CASE WHEN released_quantity + :quantity = quantity THEN 'RELEASED' ELSE status END
                 WHERE id = :id
                """).param("quantity", quantity).param("id", id).update();
    }

    void fulfilReservations(UUID orderId) {
        jdbc.sql("""
                UPDATE stock_reservations SET status = 'FULFILLED', updated_at = CURRENT_TIMESTAMP
                 WHERE order_id = ? AND status = 'COMMITTED'
                """).param(orderId).update();
    }

    Set<String> assortment(UUID locationId) {
        return new HashSet<>(jdbc.sql("SELECT sku FROM stock_balances WHERE location_id = ?")
                .param(locationId).query(String.class).list());
    }

    List<Balance> balances(UUID locationId, Collection<String> skus) {
        if (skus.isEmpty()) {
            return List.of();
        }
        JdbcClient.StatementSpec spec = jdbc.sql("SELECT location_id, sku, on_hand, reserved FROM stock_balances"
                + " WHERE sku IN (:skus)" + (locationId == null ? "" : " AND location_id = :location"))
                .param("skus", skus);
        return (locationId == null ? spec : spec.param("location", locationId)).query(Balance.class).list();
    }

    /** Yang paling sedikit lebih dulu: itu yang perlu dilihat petugas. */
    List<Balance> page(UUID locationId, Collection<String> skus, Integer atMost, int page, int size) {
        return filtered("SELECT location_id, sku, on_hand, reserved", locationId, skus, atMost,
                " ORDER BY on_hand - reserved, sku OFFSET :offset ROWS FETCH NEXT :size ROWS ONLY")
                .param("size", size).param("offset", (long) page * size).query(Balance.class).list();
    }

    long count(UUID locationId, Collection<String> skus, Integer atMost) {
        return filtered("SELECT count(*)", locationId, skus, atMost, "").query(Long.class).single();
    }

    private JdbcClient.StatementSpec filtered(String select, UUID locationId, Collection<String> skus,
                                              Integer atMost, String suffix) {
        StringBuilder sql = new StringBuilder(select).append(" FROM stock_balances WHERE location_id = :location");
        if (skus != null) {
            sql.append(skus.isEmpty() ? " AND 1 = 0" : " AND sku IN (:skus)");
        }
        if (atMost != null) {
            sql.append(" AND on_hand - reserved <= :atMost");
        }
        JdbcClient.StatementSpec spec = jdbc.sql(sql.append(suffix).toString()).param("location", locationId);
        if (skus != null && !skus.isEmpty()) {
            spec = spec.param("skus", skus);
        }
        return atMost == null ? spec : spec.param("atMost", atMost);
    }

    List<StockMovementResponse> movements(UUID locationId, String sku, int page, int size) {
        return jdbc.sql("""
                        SELECT id, sku, movement_type, quantity_delta, balance_after, source_type, source_id, actor,
                               created_at
                          FROM stock_movements WHERE location_id = :location AND sku = :sku
                         ORDER BY id DESC OFFSET :offset ROWS FETCH NEXT :size ROWS ONLY
                        """).param("location", locationId).param("sku", sku)
                .param("size", size).param("offset", (long) page * size)
                .query((rs, n) -> {
                    Timestamp created = rs.getTimestamp("created_at");
                    return new StockMovementResponse(rs.getLong("id"), rs.getString("sku"),
                            rs.getString("movement_type"), rs.getInt("quantity_delta"), rs.getInt("balance_after"),
                            rs.getString("source_type"), rs.getString("source_id"), rs.getString("actor"),
                            created.toInstant());
                }).list();
    }

    long countMovements(UUID locationId, String sku) {
        return jdbc.sql("SELECT count(*) FROM stock_movements WHERE location_id = ? AND sku = ?")
                .params(locationId, sku).query(Long.class).single();
    }

    Totals totals() {
        return jdbc.sql("""
                SELECT (SELECT count(*) FROM stock_balances) AS balances,
                       (SELECT count(*) FROM stock_movements) AS movements FROM (SELECT 1 AS one) x
                """).query(Totals.class).single();
    }

    /** Saldo tanpa pergerakan dan pergerakan tanpa saldo sama-sama selisih. */
    List<Mismatch> mismatches() {
        return jdbc.sql("""
                SELECT location_id, sku, coalesce(b.on_hand, 0) AS on_hand, coalesce(m.total, 0) AS movement_total
                  FROM stock_balances b
                  FULL JOIN (SELECT location_id, sku, sum(quantity_delta) AS total
                               FROM stock_movements GROUP BY location_id, sku) m USING (location_id, sku)
                 WHERE b.on_hand IS NULL OR b.on_hand <> coalesce(m.total, 0)
                 ORDER BY location_id, sku
                """).query(Mismatch.class).list();
    }

    /** Stok yang ditahan harus sama dengan jumlah reservasi pesanan yang masih berjalan. */
    List<ReservedMismatch> reservedMismatches() {
        return jdbc.sql("""
                SELECT location_id, sku, coalesce(b.reserved, 0) AS reserved, coalesce(r.total, 0) AS reserved_by_orders
                  FROM (SELECT location_id, sku, reserved FROM stock_balances WHERE reserved <> 0) b
                  FULL JOIN (SELECT location_id, sku, sum(quantity - released_quantity) AS total
                               FROM stock_reservations WHERE status IN ('ACTIVE', 'COMMITTED')
                              GROUP BY location_id, sku) r USING (location_id, sku)
                 WHERE coalesce(b.reserved, 0) <> coalesce(r.total, 0)
                 ORDER BY location_id, sku
                """).query(ReservedMismatch.class).list();
    }

    Set<String> skus() {
        return new HashSet<>(jdbc.sql("SELECT DISTINCT sku FROM stock_balances").query(String.class).list());
    }

    Set<UUID> locations() {
        return new HashSet<>(jdbc.sql("SELECT DISTINCT location_id FROM stock_balances").query(UUID.class).list());
    }
}
