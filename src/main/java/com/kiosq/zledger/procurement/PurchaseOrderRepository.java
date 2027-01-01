package com.kiosq.zledger.procurement;

import com.kiosq.zledger.infrastructure.db.Dialect;
import com.kiosq.zledger.procurement.PurchaseOrderResponse.ReceiptLine;
import com.kiosq.zledger.procurement.PurchaseOrderResponse.Status;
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
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * SQL pesanan pembelian dan penerimaan. Hanya dipakai di modul ini.
 */
@Repository
@RequiredArgsConstructor
class PurchaseOrderRepository {

    record Order(UUID id, String number, UUID supplierId, UUID dcId, Status status, LocalDate expectedOn, String note,
                 String createdBy, String requestHash, Instant orderedAt, Instant createdAt) {
    }

    record Item(UUID poId, String sku, String name, int quantity, long unitCost, int received) {
    }

    record Receipt(UUID id, String number, String deliveryNote, String receivedBy, String requestHash,
                   Instant createdAt) {
    }

    private final JdbcClient jdbc;
    private final Dialect dialect;

    void insert(UUID id, String number, PurchaseOrderRequest.Create request, String note, String actor, String key,
                String hash) {
        jdbc.sql("""
                INSERT INTO purchase_orders (id, po_number, supplier_id, dc_id, expected_on, note, created_by,
                                             idempotency_key, request_hash)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """).params(id, number, request.supplierId(), request.dcId(), request.expectedOn(), note, actor, key,
                hash).update();
    }

    void replaceItems(UUID poId, List<PurchaseOrderRequest.Line> lines, Map<String, String> names) {
        jdbc.sql("DELETE FROM purchase_order_items WHERE po_id = ?").param(poId).update();
        for (PurchaseOrderRequest.Line line : lines) {
            jdbc.sql("""
                    INSERT INTO purchase_order_items (po_id, sku, product_name, quantity, unit_cost)
                    VALUES (?, ?, ?, ?, ?)
                    """).params(poId, line.sku(), names.get(line.sku()), line.quantity(), line.unitCost()).update();
        }
    }

    void updateHeader(UUID id, LocalDate expectedOn, String note) {
        jdbc.sql("UPDATE purchase_orders SET expected_on = ?, note = ?, updated_at = CURRENT_TIMESTAMP WHERE id = ?")
                .params(expectedOn, note, id).update();
    }

    /** Menyeri permintaan dengan kunci yang sama dari orang yang sama sampai transaksi selesai. */
    void serialize(String scope, String key) {
        dialect.lock(scope + ":" + key);
    }

    Optional<Order> findByKey(String actor, String key) {
        return jdbc.sql("SELECT * FROM purchase_orders WHERE created_by = ? AND idempotency_key = ?")
                .params(actor, key).query(PurchaseOrderRepository::order).optional();
    }

    Optional<Order> find(UUID id) {
        return jdbc.sql("SELECT * FROM purchase_orders WHERE id = ?").param(id)
                .query(PurchaseOrderRepository::order).optional();
    }

    Optional<Order> lock(UUID id) {
        return jdbc.sql("SELECT * FROM purchase_orders WHERE id = ? FOR UPDATE").param(id)
                .query(PurchaseOrderRepository::order).optional();
    }

    /** @param dcId {@code null} berarti semua pusat distribusi */
    List<Order> search(UUID dcId, Collection<Status> statuses, int page, int size) {
        return filtered("SELECT *", dcId, statuses, " ORDER BY created_at DESC, id OFFSET :offset ROWS FETCH NEXT :size ROWS ONLY")
                .param("size", size).param("offset", (long) page * size).query(PurchaseOrderRepository::order).list();
    }

    long count(UUID dcId, Collection<Status> statuses) {
        return filtered("SELECT count(*)", dcId, statuses, "").query(Long.class).single();
    }

    private JdbcClient.StatementSpec filtered(String select, UUID dcId, Collection<Status> statuses, String suffix) {
        JdbcClient.StatementSpec spec = jdbc.sql(select + " FROM purchase_orders WHERE 1 = 1"
                + (dcId == null ? "" : " AND dc_id = :dc")
                + (statuses.isEmpty() ? "" : " AND status IN (:statuses)") + suffix);
        if (dcId != null) {
            spec = spec.param("dc", dcId);
        }
        return statuses.isEmpty() ? spec
                : spec.param("statuses", statuses.stream().map(Status::name).toList());
    }

    Map<UUID, List<Item>> items(Collection<UUID> poIds) {
        if (poIds.isEmpty()) {
            return Map.of();
        }
        return jdbc.sql("""
                SELECT po_id, sku, product_name AS name, quantity, unit_cost,
                       received_quantity AS received
                  FROM purchase_order_items WHERE po_id IN (:ids) ORDER BY product_name, sku
                """).param("ids", poIds).query(Item.class).list().stream()
                .collect(Collectors.groupingBy(Item::poId));
    }

    void setStatus(UUID id, Status status) {
        jdbc.sql("""
                UPDATE purchase_orders SET status = :status, updated_at = CURRENT_TIMESTAMP,
                       ordered_at = CASE WHEN :status = 'ORDERED' THEN CURRENT_TIMESTAMP ELSE ordered_at END
                 WHERE id = :id
                """).param("status", status.name()).param("id", id).update();
    }

    Optional<Receipt> receiptByKey(UUID poId, String key) {
        return jdbc.sql("SELECT * FROM goods_receipts WHERE po_id = ? AND idempotency_key = ?")
                .params(poId, key).query(PurchaseOrderRepository::receipt).optional();
    }

    List<Receipt> receipts(UUID poId) {
        return jdbc.sql("SELECT * FROM goods_receipts WHERE po_id = ? ORDER BY created_at DESC, id")
                .param(poId).query(PurchaseOrderRepository::receipt).list();
    }

    Map<UUID, List<ReceiptLine>> receiptLines(Collection<UUID> receiptIds) {
        record Line(UUID receiptId, ReceiptLine line) {
        }
        if (receiptIds.isEmpty()) {
            return Map.of();
        }
        return jdbc.sql("SELECT * FROM goods_receipt_items WHERE receipt_id IN (:ids) ORDER BY line_no")
                .param("ids", receiptIds)
                .query((rs, n) -> new Line(rs.getObject("receipt_id", UUID.class),
                        new ReceiptLine(rs.getString("sku"), rs.getString("lot_code"), date(rs, "expires_on"),
                                rs.getInt("accepted_quantity"), rs.getInt("rejected_quantity"),
                                rs.getString("reject_reason")))).list().stream()
                .collect(Collectors.groupingBy(Line::receiptId, Collectors.mapping(Line::line, Collectors.toList())));
    }

    void insertReceipt(UUID id, String number, UUID poId, String deliveryNote, String actor, String key, String hash) {
        jdbc.sql("""
                INSERT INTO goods_receipts (id, receipt_number, po_id, delivery_note, received_by, idempotency_key,
                                            request_hash)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """).params(id, number, poId, deliveryNote, actor, key, hash).update();
    }

    void insertReceiptLine(UUID receiptId, int lineNo, PurchaseOrderRequest.ReceiptLine line, UUID lotId) {
        jdbc.sql("""
                INSERT INTO goods_receipt_items (receipt_id, line_no, sku, lot_id, lot_code, expires_on,
                                                 accepted_quantity, rejected_quantity, reject_reason)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """).params(receiptId, lineNo, line.sku(), lotId, line.lotCode(), line.expiresOn(), line.accepted(),
                line.rejected(), line.rejectReason()).update();
    }

    void addReceived(UUID poId, String sku, int quantity) {
        jdbc.sql("UPDATE purchase_order_items SET received_quantity = received_quantity + ? WHERE po_id = ? AND sku = ?")
                .params(quantity, poId, sku).update();
    }

    /** Harga beli terakhir dari supplier ini, 0 bila belum pernah. */
    long lastCost(UUID supplierId, String sku) {
        return jdbc.sql("""
                SELECT i.unit_cost FROM purchase_order_items i JOIN purchase_orders o ON o.id = i.po_id
                 WHERE i.sku = ? AND o.supplier_id = ? AND i.unit_cost > 0 AND o.status <> 'CANCELLED'
                 ORDER BY o.created_at DESC FETCH NEXT 1 ROWS ONLY
                """).params(sku, supplierId).query((rs, n) -> rs.getLong(1)).optional().orElse(0L);
    }

    private static Order order(ResultSet rs, int row) throws SQLException {
        return new Order(rs.getObject("id", UUID.class), rs.getString("po_number"),
                rs.getObject("supplier_id", UUID.class), rs.getObject("dc_id", UUID.class),
                Status.valueOf(rs.getString("status")), date(rs, "expected_on"), rs.getString("note"),
                rs.getString("created_by"), rs.getString("request_hash"), instant(rs, "ordered_at"),
                instant(rs, "created_at"));
    }

    private static Receipt receipt(ResultSet rs, int row) throws SQLException {
        return new Receipt(rs.getObject("id", UUID.class), rs.getString("receipt_number"),
                rs.getString("delivery_note"), rs.getString("received_by"), rs.getString("request_hash"),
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
