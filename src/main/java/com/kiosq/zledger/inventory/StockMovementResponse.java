package com.kiosq.zledger.inventory;

import java.time.Instant;

/** Satu pergerakan stok yang tidak bisa diubah lagi. */
public record StockMovementResponse(long id, String sku, String type, int quantity, int balanceAfter,
                                    String sourceType, String sourceId, String actor, Instant createdAt) {
}
