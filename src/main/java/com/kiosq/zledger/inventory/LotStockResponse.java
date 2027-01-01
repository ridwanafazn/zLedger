package com.kiosq.zledger.inventory;

import java.time.LocalDate;
import java.util.UUID;

/** Sisa satu batch di satu lokasi. {@code status}: ACTIVE, EXPIRED, atau RECALLED. */
public record LotStockResponse(UUID lotId, String lotCode, LocalDate expiresOn, String status, String sku, String name,
                               int onHand) {

    LotStockResponse named(String productName) {
        return new LotStockResponse(lotId, lotCode, expiresOn, status, sku, productName, onHand);
    }
}
