package com.kiosq.zledger.procurement;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Pengiriman dari pusat distribusi ke toko.
 *
 * @param loads isi truk per batch, kosong sebelum dikirim dan di daftar
 */
public record TransferResponse(UUID id, String transferNumber, Status status, UUID fromId, String fromName, UUID toId,
                               String toName, String note, String createdBy, String dispatchedBy, Instant dispatchedAt,
                               String receivedBy, Instant receivedAt, Instant createdAt, List<Item> items,
                               List<Load> loads) {

    public enum Status { REQUESTED, IN_TRANSIT, RECEIVED, CANCELLED }

    public record Item(String sku, String name, int quantity, int sent) {
    }

    /**
     * @param lotCode  {@code null} bila batch-nya tidak diketahui
     * @param received {@code null} selama masih di jalan
     */
    public record Load(int lineNo, String sku, String name, String lotCode, LocalDate expiresOn, int quantity,
                       Integer received) {
    }
}
