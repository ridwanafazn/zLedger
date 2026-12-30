package com.kiosq.zledger.procurement;

import com.kiosq.zledger.inventory.StockPort;
import com.kiosq.zledger.procurement.TransferResponse.Status;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * SQL pengiriman antar lokasi. Hanya dipakai di modul ini.
 */
@Repository
@RequiredArgsConstructor
class TransferRepository implements StockPort.Transit {

    record Transfer(UUID id, String number, UUID fromId, UUID toId, Status status, String note, String createdBy,
                    String dispatchedBy, Instant dispatchedAt, String receivedBy, Instant receivedAt,
                    String requestHash, Instant createdAt) {
    }

    record Item(UUID transferId, String sku, String name, int quantity, int sent) {
    }

    record Loaded(int lineNo, String sku, UUID lotId, int quantity, Integer received) {
    }

    private final JdbcClient jdbc;

    void insert(UUID id, String number, TransferRequest.Create request, String note, String actor, String key,
                String hash, Map<String, String> names) {
        jdbc.sql("""
                INSERT INTO stock_transfers (id, transfer_number, from_id, to_id, note, created_by, idempotency_key,
                                             request_hash)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """).params(id, number, request.fromId(), request.toId(), note, actor, key, hash).update();
        for (TransferRequest.Line line : request.items()) {
            jdbc.sql("INSERT INTO stock_transfer_items (transfer_id, sku, product_name, quantity) VALUES (?, ?, ?, ?)")
                    .params(id, line.sku(), names.get(line.sku()), line.quantity()).update();
        }
    }

    Optional<Transfer> findByKey(String actor, String key) {
        return jdbc.sql("SELECT * FROM stock_transfers WHERE created_by = ? AND idempotency_key = ?")
                .params(actor, key).query(TransferRepository::transfer).optional();
    }

    Optional<Transfer> find(UUID id) {
        return jdbc.sql("SELECT * FROM stock_transfers WHERE id = ?").param(id)
                .query(TransferRepository::transfer).optional();
    }

    Optional<Transfer> lock(UUID id) {
        return jdbc.sql("SELECT * FROM stock_transfers WHERE id = ? FOR UPDATE").param(id)
                .query(TransferRepository::transfer).optional();
    }

    List<Transfer> search(UUID fromId, UUID toId, Collection<Status> statuses, int page, int size) {
        return filtered("SELECT *", fromId, toId, statuses,
                " ORDER BY created_at DESC, id OFFSET :offset ROWS FETCH NEXT :size ROWS ONLY")
                .param("size", size).param("offset", (long) page * size).query(TransferRepository::transfer).list();
    }

    long count(UUID fromId, UUID toId, Collection<Status> statuses) {
        return filtered("SELECT count(*)", fromId, toId, statuses, "").query(Long.class).single();
    }

    private JdbcClient.StatementSpec filtered(String select, UUID fromId, UUID toId, Collection<Status> statuses,
                                              String suffix) {
        JdbcClient.StatementSpec spec = jdbc.sql(select + " FROM stock_transfers WHERE 1 = 1"
                + (fromId == null ? "" : " AND from_id = :from") + (toId == null ? "" : " AND to_id = :to")
                + (statuses.isEmpty() ? "" : " AND status IN (:statuses)") + suffix);
        if (fromId != null) {
            spec = spec.param("from", fromId);
        }
        if (toId != null) {
            spec = spec.param("to", toId);
        }
        return statuses.isEmpty() ? spec
                : spec.param("statuses", statuses.stream().map(Status::name).toList());
    }

    Map<UUID, List<Item>> items(Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        return jdbc.sql("""
                SELECT transfer_id, sku, product_name AS name, quantity, sent_quantity AS sent
                  FROM stock_transfer_items WHERE transfer_id IN (:ids) ORDER BY product_name, sku
                """).param("ids", ids).query(Item.class).list().stream()
                .collect(Collectors.groupingBy(Item::transferId));
    }

    List<Loaded> loads(UUID id) {
        return jdbc.sql("""
                SELECT line_no, sku, lot_id, quantity, received_quantity AS received
                  FROM stock_transfer_lots WHERE transfer_id = ? ORDER BY line_no
                """).param(id).query(Loaded.class).list();
    }

    void load(UUID id, int lineNo, String sku, StockPort.Share share) {
        jdbc.sql("INSERT INTO stock_transfer_lots (transfer_id, line_no, sku, lot_id, quantity) VALUES (?, ?, ?, ?, ?)")
                .params(id, lineNo, sku, share.lotId(), share.quantity()).update();
    }

    void sent(UUID id, String sku, int quantity) {
        jdbc.sql("UPDATE stock_transfer_items SET sent_quantity = ? WHERE transfer_id = ? AND sku = ?")
                .params(quantity, id, sku).update();
    }

    void received(UUID id, int lineNo, int quantity) {
        jdbc.sql("UPDATE stock_transfer_lots SET received_quantity = ? WHERE transfer_id = ? AND line_no = ?")
                .params(quantity, id, lineNo).update();
    }

    void dispatched(UUID id, String actor) {
        jdbc.sql("UPDATE stock_transfers SET status = 'IN_TRANSIT', dispatched_by = ?, dispatched_at = CURRENT_TIMESTAMP WHERE id = ?")
                .params(actor, id).update();
    }

    void arrived(UUID id, String actor) {
        jdbc.sql("UPDATE stock_transfers SET status = 'RECEIVED', received_by = ?, received_at = CURRENT_TIMESTAMP WHERE id = ?")
                .params(actor, id).update();
    }

    void cancel(UUID id) {
        jdbc.sql("UPDATE stock_transfers SET status = 'CANCELLED' WHERE id = ?").param(id).update();
    }

    @Override
    public List<Load> carrying(UUID lotId) {
        return jdbc.sql("""
                SELECT t.id AS transfer_id, t.transfer_number, t.from_id, t.to_id, l.quantity
                  FROM stock_transfer_lots l JOIN stock_transfers t ON t.id = l.transfer_id
                 WHERE l.lot_id = ? AND t.status = 'IN_TRANSIT' ORDER BY t.dispatched_at, t.id
                """).param(lotId).query(Load.class).list();
    }

    private static Transfer transfer(ResultSet rs, int row) throws SQLException {
        return new Transfer(rs.getObject("id", UUID.class), rs.getString("transfer_number"),
                rs.getObject("from_id", UUID.class), rs.getObject("to_id", UUID.class),
                Status.valueOf(rs.getString("status")), rs.getString("note"), rs.getString("created_by"),
                rs.getString("dispatched_by"), instant(rs, "dispatched_at"), rs.getString("received_by"),
                instant(rs, "received_at"), rs.getString("request_hash"), instant(rs, "created_at"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }
}
