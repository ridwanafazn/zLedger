package com.kiosq.zledger.domain.events;

import java.time.Instant;
import java.util.UUID;

/**
 * Payload topik {@code stock-events}, versi 1: satu pergerakan stok. Kuncinya {@code locationId:sku}, jadi urutan per
 * barang di satu lokasi terjaga.
 */
public record StockMovedEvent(long movementId, UUID locationId, String sku, String type, int quantity,
                              int balanceAfter, Instant occurredAt) {

    public static final String TOPIC = "stock-events";
    public static final String TYPE = "STOCK_MOVED";
}
