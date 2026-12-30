package com.kiosq.zledger.order;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Satu pesanan. {@code history} hanya terisi di detail.
 *
 * @param pointsEarned poin yang dikreditkan beberapa detik setelah pembayaran
 * @param processing   perubahan terakhirnya belum selesai, misalnya pembayaran yang menunggu jawaban ledger
 * @param nextStatus   langkah toko berikutnya, {@code null} bila tidak ada
 */
public record OrderResponse(UUID id, String orderNumber, String ownerId, OrderStatus status, OrderStatus nextStatus,
                            Store store, String fulfillment, String deliveryAddress, long subtotal, long discount,
                            long total, long paidIdr, long paidPoints, long pointsEarned, UUID paymentTransactionId,
                            Instant expiresAt, Instant createdAt, List<Item> items, List<RefundResponse> refunds,
                            List<Step> history, boolean processing) {

    public record Store(UUID id, String name, String city) {
    }

    /** {@code discount} adalah bagian potongan voucher untuk baris ini. */
    public record Item(UUID id, String sku, String name, long unitPrice, int quantity, long discount,
                       int refundedQuantity) {
    }

    public record Step(OrderStatus status, String actor, String note, Instant at) {
    }
}
