package com.kiosq.zledger.order;

import java.time.Instant;
import java.util.UUID;

/**
 * Payload topik {@code order-events}, versi 1. Kuncinya {@code orderId}, jadi urutan per pesanan terjaga.
 */
public record OrderEvent(UUID orderId, String orderNumber, String ownerId, UUID locationId, OrderStatus status,
                         long total, UUID refundId, Instant occurredAt) {

    static final String TOPIC = "order-events";
    static final String PAID = "ORDER_PAID";
    static final String COMPLETED = "ORDER_COMPLETED";
    static final String REFUNDED = "ORDER_REFUNDED";
}
