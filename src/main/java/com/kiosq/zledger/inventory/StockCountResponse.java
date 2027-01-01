package com.kiosq.zledger.inventory;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Satu opname.
 *
 * @param differences jumlah barang yang selisih; {@code null} selama masih dihitung
 * @param items       kosong di daftar
 */
public record StockCountResponse(UUID id, String countNumber, UUID locationId, String locationName, Status status,
                                 int counted, Integer differences, String createdBy, String submittedBy,
                                 Instant submittedAt, String decidedBy, Instant decidedAt, String note,
                                 Instant createdAt, List<Item> items) {

    public enum Status { COUNTING, SUBMITTED, APPROVED, REJECTED, CANCELLED }

    /** @param system stok tercatat saat dihitung; {@code null} selama masih dihitung, supaya petugas tidak menyalinnya */
    public record Item(String sku, String name, String unit, int counted, Integer system, String countedBy,
                       Instant countedAt) {
    }
}
