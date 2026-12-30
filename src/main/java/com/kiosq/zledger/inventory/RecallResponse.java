package com.kiosq.zledger.inventory;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * Satu penarikan batch.
 *
 * @param quarantined jumlah yang sudah dikeluarkan dari stok
 * @param onShelf     masih tertahan karena sudah dipesan; tidak bisa diserahkan dan dikeluarkan begitu pesanannya lepas
 * @param cleared     dari {@code places} lokasi, yang petugasnya sudah menyatakan raknya bersih
 */
public record RecallResponse(UUID id, String recallNumber, UUID lotId, String lotCode, LocalDate expiresOn, String sku,
                             String name, String reason, int quarantined, int onShelf, int places, int cleared,
                             String createdBy, Instant createdAt) {

    RecallResponse named(String productName) {
        return new RecallResponse(id, recallNumber, lotId, lotCode, expiresOn, sku, productName, reason, quarantined,
                onShelf, places, cleared, createdBy, createdAt);
    }
}
