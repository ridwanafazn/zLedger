package com.kiosq.zledger.order;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Satu pengajuan pengembalian. Selama {@code REQUESTED}, nilainya perkiraan menurut barang yang sudah kembali.
 *
 * @param subsidy bagian potongan voucher yang kembali ke kantor pusat, bukan ke pembeli
 */
public record RefundResponse(UUID id, UUID orderId, String orderNumber, String ownerId, String status, String reason,
                             long idr, long points, long subsidy, long pointsRevoked, UUID transactionId,
                             String requestedBy, String decidedBy, String note, boolean handedOver,
                             Instant createdAt, Instant decidedAt, List<Item> items) {

    public static final String REQUESTED = "REQUESTED";
    public static final String COMPLETED = "COMPLETED";
    public static final String REJECTED = "REJECTED";

    public record Item(String sku, String name, int quantity, boolean restock) {
    }
}
