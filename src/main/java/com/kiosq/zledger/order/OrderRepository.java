package com.kiosq.zledger.order;

import com.kiosq.zledger.inventory.OrderStock;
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
 * SQL pesanan. Hanya dipakai di modul ini.
 */
@Repository
@RequiredArgsConstructor
class OrderRepository implements OrderStock.OrderNumbers {

    record Order(UUID id, String number, String ownerId, UUID locationId, String fulfillment, String address,
                 OrderStatus status, long subtotal, long discount, long total, long paidIdr, long paidPoints,
                 UUID paymentId, String requestHash, Instant expiresAt, Instant createdAt) {
    }

    record Item(UUID id, UUID orderId, String sku, String name, long unitPrice, int quantity, long discount,
                int refunded) {
        OrderMath.Line line(int refundedNow) {
            return new OrderMath.Line(unitPrice, quantity, discount, refunded + refundedNow);
        }
    }

    record Refund(UUID id, UUID orderId, String status, String reason, long idr, long points, long subsidy,
                  long pointsRevoked, UUID transactionId, String requestedBy, String decidedBy, String note,
                  Instant createdAt, Instant decidedAt) {
    }

    record RefundItem(UUID refundId, UUID itemId, int quantity, boolean restock) {
    }

    /** @param statuses kosong berarti semua */
    record Filter(String ownerId, UUID locationId, Collection<OrderStatus> statuses, boolean oldestFirst,
                  int page, int size) {
    }

    private final JdbcClient jdbc;

    /** Pesanan dari pembeli yang sama antre: kunci idempotency dan batas pesanan terbuka diperiksa bergantian. */
    void lockOwner(String ownerId) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))").param("orders:" + ownerId)
                .query((rs, n) -> 0).single();
    }

    Optional<Order> findByKey(String ownerId, String key) {
        return jdbc.sql("SELECT * FROM orders WHERE owner_id = ? AND idempotency_key = ?")
                .params(ownerId, key).query(OrderRepository::order).optional();
    }

    int countPending(String ownerId) {
        return jdbc.sql("SELECT count(*) FROM orders WHERE owner_id = ? AND status = 'PENDING_PAYMENT' AND expires_at > now()")
                .param(ownerId).query(Integer.class).single();
    }

    void insert(Order order, String key) {
        jdbc.sql("""
                INSERT INTO orders (id, order_number, owner_id, location_id, fulfillment, delivery_address, subtotal,
                                    discount, total, idempotency_key, request_hash, expires_at, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """).params(order.id(), order.number(), order.ownerId(), order.locationId(), order.fulfillment(),
                order.address(), order.subtotal(), order.discount(), order.total(), key, order.requestHash(),
                Timestamp.from(order.expiresAt()), Timestamp.from(order.createdAt())).update();
    }

    void insertItem(Item item, int lineNo) {
        jdbc.sql("""
                INSERT INTO order_items (id, order_id, line_no, sku, product_name, unit_price, quantity, line_discount)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """).params(item.id(), item.orderId(), lineNo, item.sku(), item.name(), item.unitPrice(),
                item.quantity(), item.discount()).update();
    }

    Optional<Order> find(UUID id) {
        return jdbc.sql("SELECT * FROM orders WHERE id = ?").param(id).query(OrderRepository::order).optional();
    }

    Optional<Order> lock(UUID id) {
        return jdbc.sql("SELECT * FROM orders WHERE id = ? FOR UPDATE").param(id)
                .query(OrderRepository::order).optional();
    }

    /** Dilewati bila sedang dibayar atau dibatalkan, atau sudah ditangani instance lain. */
    Optional<Order> lockIfDue(UUID id) {
        return jdbc.sql("""
                SELECT * FROM orders WHERE id = ? AND status = 'PENDING_PAYMENT' AND expires_at <= now()
                   FOR UPDATE SKIP LOCKED
                """).param(id).query(OrderRepository::order).optional();
    }

    List<UUID> due(int limit) {
        return jdbc.sql("""
                SELECT id FROM orders o WHERE status = 'PENDING_PAYMENT' AND expires_at <= now()
                   AND NOT EXISTS (SELECT 1 FROM order_sagas s WHERE s.order_id = o.id AND s.status = 'RUNNING')
                 ORDER BY expires_at LIMIT ?
                """).param(limit).query(UUID.class).list();
    }

    void setDiscount(UUID id, long discount) {
        jdbc.sql("UPDATE orders SET discount = ?, total = subtotal - ? WHERE id = ?").params(discount, discount, id).update();
    }

    void setItemDiscount(UUID itemId, long discount) {
        jdbc.sql("UPDATE order_items SET line_discount = ? WHERE id = ?").params(discount, itemId).update();
    }

    /** Pesanan yang gagal dibuat. Pembelinya tidak pernah menerimanya, jadi kuncinya boleh dipakai lagi. */
    void delete(UUID id) {
        jdbc.sql("DELETE FROM order_status_history WHERE order_id = ?").param(id).update();
        jdbc.sql("DELETE FROM order_items WHERE order_id = ?").param(id).update();
        jdbc.sql("DELETE FROM orders WHERE id = ?").param(id).update();
    }

    void markPaid(UUID id, UUID paymentId, long idr, long points) {
        jdbc.sql("""
                UPDATE orders SET status = 'PAID', payment_transaction_id = ?, paid_idr = ?, paid_points = ?,
                       version = version + 1, updated_at = now() WHERE id = ?
                """).params(paymentId, idr, points, id).update();
    }

    void setStatus(UUID id, OrderStatus status) {
        jdbc.sql("UPDATE orders SET status = ?, version = version + 1, updated_at = now() WHERE id = ?")
                .params(status.name(), id).update();
    }

    void addHistory(UUID id, OrderStatus from, OrderStatus to, String actor, String note) {
        jdbc.sql("""
                INSERT INTO order_status_history (order_id, from_status, to_status, actor, note) VALUES (?, ?, ?, ?, ?)
                """).params(id, from == null ? null : from.name(), to.name(), actor, note).update();
    }

    List<OrderResponse.Step> history(UUID id) {
        return jdbc.sql("""
                SELECT to_status, actor, note, created_at FROM order_status_history WHERE order_id = ? ORDER BY id
                """).param(id).query((rs, n) -> new OrderResponse.Step(OrderStatus.valueOf(rs.getString(1)),
                rs.getString(2), rs.getString(3), instant(rs, "created_at"))).list();
    }

    List<Order> search(Filter filter) {
        return filtered("SELECT *", filter, filter.oldestFirst()
                ? " ORDER BY created_at, id LIMIT :size OFFSET :offset"
                : " ORDER BY created_at DESC, id LIMIT :size OFFSET :offset")
                .param("size", filter.size()).param("offset", (long) filter.page() * filter.size())
                .query(OrderRepository::order).list();
    }

    long count(Filter filter) {
        return filtered("SELECT count(*)", filter, "").query(Long.class).single();
    }

    private JdbcClient.StatementSpec filtered(String select, Filter filter, String suffix) {
        StringBuilder sql = new StringBuilder(select).append(" FROM orders WHERE TRUE");
        if (filter.ownerId() != null) {
            sql.append(" AND owner_id = :owner");
        }
        if (filter.locationId() != null) {
            sql.append(" AND location_id = :location");
        }
        if (!filter.statuses().isEmpty()) {
            sql.append(" AND status = ANY(:statuses)");
        }
        JdbcClient.StatementSpec spec = jdbc.sql(sql.append(suffix).toString());
        if (filter.ownerId() != null) {
            spec = spec.param("owner", filter.ownerId());
        }
        if (filter.locationId() != null) {
            spec = spec.param("location", filter.locationId());
        }
        return filter.statuses().isEmpty() ? spec
                : spec.param("statuses", filter.statuses().stream().map(OrderStatus::name).toArray(String[]::new));
    }

    Map<UUID, Order> findAll(Collection<UUID> ids) {
        return jdbc.sql("SELECT * FROM orders WHERE id = ANY(:ids)").param("ids", ids.toArray(UUID[]::new))
                .query(OrderRepository::order).list().stream()
                .collect(Collectors.toMap(Order::id, order -> order));
    }

    Map<UUID, List<Item>> items(Collection<UUID> orderIds) {
        return jdbc.sql("""
                SELECT id, order_id, sku, product_name, unit_price, quantity, line_discount, refunded_quantity
                  FROM order_items WHERE order_id = ANY(:ids) ORDER BY order_id, line_no
                """).param("ids", orderIds.toArray(UUID[]::new))
                .query((rs, n) -> new Item(uuid(rs, "id"), uuid(rs, "order_id"), rs.getString("sku"),
                        rs.getString("product_name"), money(rs, "unit_price"), rs.getInt("quantity"),
                        money(rs, "line_discount"), rs.getInt("refunded_quantity"))).list().stream()
                .collect(Collectors.groupingBy(Item::orderId));
    }

    void addRefunded(UUID itemId, int quantity) {
        jdbc.sql("UPDATE order_items SET refunded_quantity = refunded_quantity + ? WHERE id = ?")
                .params(quantity, itemId).update();
    }

    Optional<Refund> findRefundByKey(UUID orderId, String key) {
        return jdbc.sql("SELECT * FROM order_refunds WHERE order_id = ? AND idempotency_key = ?")
                .params(orderId, key).query(OrderRepository::refund).optional();
    }

    Optional<Refund> findRefund(UUID id) {
        return jdbc.sql("SELECT * FROM order_refunds WHERE id = ?").param(id)
                .query(OrderRepository::refund).optional();
    }

    void insertRefund(Refund refund, String key) {
        jdbc.sql("""
                INSERT INTO order_refunds (id, order_id, reason, refund_idr, refund_points, refund_subsidy,
                                           requested_by, idempotency_key)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """).params(refund.id(), refund.orderId(), refund.reason(), refund.idr(), refund.points(),
                refund.subsidy(), refund.requestedBy(), key).update();
    }

    void insertRefundItem(RefundItem item) {
        jdbc.sql("INSERT INTO order_refund_items (refund_id, order_item_id, quantity) VALUES (?, ?, ?)")
                .params(item.refundId(), item.itemId(), item.quantity()).update();
    }

    void setRestock(UUID refundId, UUID itemId) {
        jdbc.sql("UPDATE order_refund_items SET restock = TRUE WHERE refund_id = ? AND order_item_id = ?")
                .params(refundId, itemId).update();
    }

    void decide(UUID refundId, String status, String actor, String note, UUID transactionId, long pointsRevoked) {
        jdbc.sql("""
                UPDATE order_refunds SET status = ?, decided_by = ?, decision_note = ?, refund_transaction_id = ?,
                       points_revoked = ?, decided_at = now() WHERE id = ?
                """).params(status, actor, note, transactionId, pointsRevoked, refundId).update();
    }

    List<Refund> refunds(Collection<UUID> orderIds) {
        return jdbc.sql("SELECT * FROM order_refunds WHERE order_id = ANY(:ids) ORDER BY created_at, id")
                .param("ids", orderIds.toArray(UUID[]::new)).query(OrderRepository::refund).list();
    }

    List<Refund> searchRefunds(String status, int page, int size) {
        String order = RefundResponse.REQUESTED.equals(status) ? " ORDER BY created_at, id" : " ORDER BY created_at DESC, id";
        return jdbc.sql("SELECT * FROM order_refunds WHERE (cast(:status AS varchar) IS NULL OR status = :status)"
                        + order + " LIMIT :size OFFSET :offset")
                .param("status", status).param("size", size).param("offset", (long) page * size)
                .query(OrderRepository::refund).list();
    }

    long countRefunds(String status) {
        return jdbc.sql("SELECT count(*) FROM order_refunds WHERE (cast(:status AS varchar) IS NULL OR status = :status)")
                .param("status", status).query(Long.class).single();
    }

    Map<UUID, List<RefundItem>> refundItems(Collection<UUID> refundIds) {
        return jdbc.sql("""
                SELECT refund_id, order_item_id AS item_id, quantity, restock FROM order_refund_items
                 WHERE refund_id = ANY(:ids)
                """).param("ids", refundIds.toArray(UUID[]::new)).query(RefundItem.class).list().stream()
                .collect(Collectors.groupingBy(RefundItem::refundId));
    }

    private static Order order(ResultSet rs, int row) throws SQLException {
        return new Order(uuid(rs, "id"), rs.getString("order_number"), rs.getString("owner_id"),
                uuid(rs, "location_id"), rs.getString("fulfillment"), rs.getString("delivery_address"),
                OrderStatus.valueOf(rs.getString("status")), money(rs, "subtotal"), money(rs, "discount"),
                money(rs, "total"), money(rs, "paid_idr"), money(rs, "paid_points"),
                uuid(rs, "payment_transaction_id"), rs.getString("request_hash"), instant(rs, "expires_at"),
                instant(rs, "created_at"));
    }

    private static Refund refund(ResultSet rs, int row) throws SQLException {
        return new Refund(uuid(rs, "id"), uuid(rs, "order_id"), rs.getString("status"), rs.getString("reason"),
                money(rs, "refund_idr"), money(rs, "refund_points"), money(rs, "refund_subsidy"),
                money(rs, "points_revoked"), uuid(rs, "refund_transaction_id"), rs.getString("requested_by"),
                rs.getString("decided_by"), rs.getString("decision_note"), instant(rs, "created_at"),
                instant(rs, "decided_at"));
    }

    private static UUID uuid(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, UUID.class);
    }

    private static long money(ResultSet rs, String column) throws SQLException {
        return rs.getBigDecimal(column).longValueExact();
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }

    @Override
    public Map<UUID, String> numbers(Collection<UUID> orderIds) {
        return findAll(orderIds).values().stream().collect(Collectors.toMap(Order::id, Order::number));
    }
}
