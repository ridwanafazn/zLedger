package com.kiosq.zledger.inventory;

import com.kiosq.zledger.infrastructure.db.Dialect;
import com.kiosq.zledger.inventory.StockCountResponse.Status;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * SQL opname. Hanya dipakai di modul ini.
 */
@Repository
@RequiredArgsConstructor
class StockCountRepository {

    record Count(UUID id, String number, UUID locationId, Status status, String createdBy, String submittedBy,
                 Instant submittedAt, String decidedBy, Instant decidedAt, String note, Instant createdAt,
                 int counted, int differences) {
    }

    record Item(String sku, int system, int counted, String countedBy, Instant countedAt) {
    }

    private static final String SELECT = """
            SELECT c.*, (SELECT count(*) FROM stock_count_items i WHERE i.count_id = c.id) AS counted,
                   (SELECT count(*) FROM stock_count_items i
                     WHERE i.count_id = c.id AND counted_quantity <> system_quantity) AS differences
              FROM stock_counts c
            """;

    private final JdbcClient jdbc;
    private final Dialect dialect;

    /** @return kosong bila lokasi ini masih punya opname yang belum selesai */
    Optional<UUID> open(String number, UUID locationId, String actor) {
        UUID id = UUID.randomUUID();
        return dialect.insertIfAbsent("stock_counts", "uk_stock_counts_open", "id, count_number, location_id, created_by",
                id, number, locationId, actor) == 1 ? Optional.of(id) : Optional.empty();
    }

    Optional<Count> find(UUID id) {
        return jdbc.sql(SELECT + " WHERE c.id = ?").param(id).query(StockCountRepository::count).optional();
    }

    Optional<Count> lock(UUID id) {
        // Dikunci dulu, baru dihitung: jumlah barang harus dari sesudah kunci didapat.
        jdbc.sql("SELECT id FROM stock_counts WHERE id = ? FOR UPDATE").param(id).query(UUID.class).optional();
        return find(id);
    }

    /** @param locationId {@code null} berarti semua lokasi */
    List<Count> search(UUID locationId, Status status, int page, int size) {
        return filtered(SELECT, locationId, status, " ORDER BY c.created_at DESC, c.id OFFSET :offset ROWS FETCH NEXT :size ROWS ONLY")
                .param("size", size).param("offset", (long) page * size).query(StockCountRepository::count).list();
    }

    long count(UUID locationId, Status status) {
        return filtered("SELECT count(*) FROM stock_counts c", locationId, status, "").query(Long.class).single();
    }

    private JdbcClient.StatementSpec filtered(String select, UUID locationId, Status status, String suffix) {
        JdbcClient.StatementSpec spec = jdbc.sql(select + " WHERE 1 = 1"
                + (locationId == null ? "" : " AND c.location_id = :location")
                + (status == null ? "" : " AND c.status = :status") + suffix);
        if (locationId != null) {
            spec = spec.param("location", locationId);
        }
        return status == null ? spec : spec.param("status", status.name());
    }

    void saveLine(UUID countId, String sku, int system, int counted, String actor) {
        if (dialect.insertIfAbsent("stock_count_items", "pk_stock_count_items",
                "count_id, sku, system_quantity, counted_quantity, counted_by",
                countId, sku, system, counted, actor) == 0) {
            jdbc.sql("""
                    UPDATE stock_count_items SET system_quantity = ?, counted_quantity = ?, counted_by = ?,
                           counted_at = CURRENT_TIMESTAMP WHERE count_id = ? AND sku = ?
                    """).params(system, counted, actor, countId, sku).update();
        }
    }

    List<Item> items(UUID countId) {
        return jdbc.sql("""
                SELECT sku, system_quantity, counted_quantity, counted_by, counted_at
                  FROM stock_count_items WHERE count_id = ? ORDER BY sku
                """).param(countId).query((rs, n) -> new Item(rs.getString("sku"), rs.getInt("system_quantity"),
                rs.getInt("counted_quantity"), rs.getString("counted_by"), instant(rs, "counted_at"))).list();
    }

    void submit(UUID id, String actor) {
        jdbc.sql("UPDATE stock_counts SET status = 'SUBMITTED', submitted_by = ?, submitted_at = CURRENT_TIMESTAMP WHERE id = ?")
                .params(actor, id).update();
    }

    void decide(UUID id, Status status, String actor, String note) {
        jdbc.sql("UPDATE stock_counts SET status = ?, decided_by = ?, decided_at = CURRENT_TIMESTAMP, note = ? WHERE id = ?")
                .params(status.name(), actor, note, id).update();
    }

    private static Count count(ResultSet rs, int row) throws SQLException {
        return new Count(rs.getObject("id", UUID.class), rs.getString("count_number"),
                rs.getObject("location_id", UUID.class), Status.valueOf(rs.getString("status")),
                rs.getString("created_by"), rs.getString("submitted_by"), instant(rs, "submitted_at"),
                rs.getString("decided_by"), instant(rs, "decided_at"), rs.getString("note"),
                instant(rs, "created_at"), rs.getInt("counted"), rs.getInt("differences"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }
}
