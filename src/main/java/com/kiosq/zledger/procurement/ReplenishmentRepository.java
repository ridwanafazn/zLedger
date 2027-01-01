package com.kiosq.zledger.procurement;

import com.kiosq.zledger.infrastructure.db.Dialect;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * SQL aturan dan usulan restock. Hanya dipakai di modul ini.
 */
@Repository
@RequiredArgsConstructor
class ReplenishmentRepository {

    record Rule(UUID locationId, String sku, int min, int target, UUID sourceDcId, UUID supplierId) {
    }

    record Suggestion(UUID id, UUID locationId, String sku, int quantity, int available, int incoming, String status,
                      String resultType, UUID resultId, String decidedBy, Instant createdAt) {
    }

    /** Menuju ke lokasi (positif) atau sudah dijanjikan keluar darinya (negatif). */
    record Pending(String sku, long quantity) {
    }

    private static final String RULE = "SELECT location_id, sku, min_quantity AS min, target_quantity AS target,"
            + " source_dc_id, supplier_id FROM reorder_rules";

    private final JdbcClient jdbc;
    private final Dialect dialect;

    void save(ReorderRequest.Rule rule, String actor) {
        if (dialect.insertIfAbsent("reorder_rules", "pk_reorder_rules",
                "location_id, sku, min_quantity, target_quantity, source_dc_id, supplier_id, updated_by",
                rule.locationId(), rule.sku(), rule.min(), rule.target(), rule.sourceDcId(), rule.supplierId(),
                actor) == 0) {
            jdbc.sql("""
                    UPDATE reorder_rules SET min_quantity = ?, target_quantity = ?, source_dc_id = ?, supplier_id = ?,
                           updated_by = ?, updated_at = CURRENT_TIMESTAMP WHERE location_id = ? AND sku = ?
                    """).params(rule.min(), rule.target(), rule.sourceDcId(), rule.supplierId(), actor,
                    rule.locationId(), rule.sku()).update();
        }
    }

    void delete(UUID locationId, String sku) {
        jdbc.sql("DELETE FROM reorder_rules WHERE location_id = ? AND sku = ?").params(locationId, sku).update();
    }

    List<Rule> rules(UUID locationId) {
        return jdbc.sql(RULE + " WHERE location_id = ? ORDER BY sku").param(locationId).query(Rule.class).list();
    }

    List<UUID> ruledLocations() {
        return jdbc.sql("SELECT DISTINCT location_id FROM reorder_rules ORDER BY 1").query(UUID.class).list();
    }

    /** Satu perhitungan per barang per lokasi pada satu waktu; semuanya mulai dari kunci ini. */
    Optional<Rule> lockRule(UUID locationId, String sku) {
        return jdbc.sql(RULE + " WHERE location_id = ? AND sku = ? FOR UPDATE").params(locationId, sku)
                .query(Rule.class).optional();
    }

    /**
     * Barang yang sudah diminta tetapi belum masuk stok, dikurangi yang sudah diminta toko dari DC ini.
     *
     * @param sku {@code null} berarti semua barang
     */
    Map<String, Integer> pending(UUID locationId, String sku) {
        JdbcClient.StatementSpec spec = jdbc.sql("""
                SELECT sku, sum(quantity) AS quantity FROM (
                    SELECT i.sku, CASE t.status WHEN 'REQUESTED' THEN i.quantity ELSE i.sent_quantity END AS quantity
                      FROM stock_transfers t JOIN stock_transfer_items i ON i.transfer_id = t.id
                     WHERE t.to_id = :location AND t.status IN ('REQUESTED', 'IN_TRANSIT')
                    UNION ALL
                    SELECT i.sku, -i.quantity
                      FROM stock_transfers t JOIN stock_transfer_items i ON i.transfer_id = t.id
                     WHERE t.from_id = :location AND t.status = 'REQUESTED'
                    UNION ALL
                    SELECT i.sku, i.quantity - i.received_quantity
                      FROM purchase_orders o JOIN purchase_order_items i ON i.po_id = o.id
                     WHERE o.dc_id = :location AND o.status IN ('DRAFT', 'ORDERED', 'PARTIALLY_RECEIVED')
                ) p
                """ + (sku == null ? "" : " WHERE sku = :sku") + " GROUP BY sku").param("location", locationId);
        return (sku == null ? spec : spec.param("sku", sku)).query(Pending.class).list().stream()
                .collect(Collectors.toMap(Pending::sku, pending -> Math.toIntExact(pending.quantity())));
    }

    void suggest(UUID locationId, String sku, int quantity, int available, int incoming) {
        // Diulang bila usulannya diputuskan orang tepat di antara keduanya.
        while (dialect.insertIfAbsent("replenishment_suggestions", "uk_replenishment_open",
                "id, location_id, sku, quantity, available, incoming", UUID.randomUUID(), locationId, sku, quantity,
                available, incoming) == 0 && jdbc.sql("""
                UPDATE replenishment_suggestions SET quantity = ?, available = ?, incoming = ?,
                       updated_at = CURRENT_TIMESTAMP WHERE location_id = ? AND sku = ? AND status = 'OPEN'
                """).params(quantity, available, incoming, locationId, sku).update() == 0) {
            Thread.onSpinWait();
        }
    }

    void obsolete(UUID locationId, String sku) {
        jdbc.sql("""
                UPDATE replenishment_suggestions SET status = 'OBSOLETE', updated_at = CURRENT_TIMESTAMP
                 WHERE location_id = ? AND sku = ? AND status = 'OPEN'
                """).params(locationId, sku).update();
    }

    Optional<Suggestion> find(UUID id) {
        return jdbc.sql("SELECT * FROM replenishment_suggestions WHERE id = ?").param(id)
                .query(ReplenishmentRepository::suggestion).optional();
    }

    /** @return usulan yang masih terbuka per barang: jumlahnya */
    Map<String, Integer> open(UUID locationId) {
        return jdbc.sql("SELECT sku, quantity FROM replenishment_suggestions WHERE location_id = ? AND status = 'OPEN'")
                .param(locationId).query(Pending.class).list().stream()
                .collect(Collectors.toMap(Pending::sku, open -> Math.toIntExact(open.quantity())));
    }

    /** @return false bila usulannya sudah diputuskan */
    boolean decide(UUID id, String status, String resultType, UUID resultId, String actor) {
        return jdbc.sql("""
                UPDATE replenishment_suggestions
                   SET status = ?, result_type = ?, result_id = ?, decided_by = ?, decided_at = CURRENT_TIMESTAMP, updated_at = CURRENT_TIMESTAMP
                 WHERE id = ? AND status = 'OPEN'
                """).params(status, resultType, resultId, actor, id).update() == 1;
    }

    /** Yang paling kosong lebih dulu untuk usulan terbuka. */
    List<Suggestion> search(String status, UUID locationId, int page, int size) {
        return filtered("SELECT *", status, locationId,
                " ORDER BY " + ("OPEN".equals(status) ? "available + incoming, " : "") + "created_at DESC, id"
                        + " OFFSET :offset ROWS FETCH NEXT :size ROWS ONLY")
                .param("size", size).param("offset", (long) page * size)
                .query(ReplenishmentRepository::suggestion).list();
    }

    long count(String status, UUID locationId) {
        return filtered("SELECT count(*)", status, locationId, "").query(Long.class).single();
    }

    private JdbcClient.StatementSpec filtered(String select, String status, UUID locationId, String suffix) {
        JdbcClient.StatementSpec spec = jdbc.sql(select + " FROM replenishment_suggestions WHERE status = :status"
                + (locationId == null ? "" : " AND location_id = :location") + suffix).param("status", status);
        return locationId == null ? spec : spec.param("location", locationId);
    }

    private static Suggestion suggestion(ResultSet rs, int row) throws SQLException {
        Timestamp created = rs.getTimestamp("created_at");
        return new Suggestion(rs.getObject("id", UUID.class), rs.getObject("location_id", UUID.class),
                rs.getString("sku"), rs.getInt("quantity"), rs.getInt("available"), rs.getInt("incoming"),
                rs.getString("status"), rs.getString("result_type"), rs.getObject("result_id", UUID.class),
                rs.getString("decided_by"), created.toInstant());
    }
}
