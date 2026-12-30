package com.kiosq.zledger.inventory;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/** Barang yang sudah dikeluarkan dari stok dan harus diambil dari rak. {@code removedBy} kosong berarti belum. */
public record QuarantineResponse(UUID locationId, UUID lotId, String lotCode, LocalDate expiresOn, String sku,
                                 String name, int quantity, String reason, String removedBy, Instant removedAt,
                                 Instant createdAt) {

    QuarantineResponse named(String productName) {
        return new QuarantineResponse(locationId, lotId, lotCode, expiresOn, sku, productName, quantity, reason,
                removedBy, removedAt, createdAt);
    }
}
