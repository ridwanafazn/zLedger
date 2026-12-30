package com.kiosq.zledger.order;

import com.kiosq.zledger.infrastructure.ResourceConflictException;

import java.util.Set;

/**
 * Perjalanan satu pesanan (ADR-008).
 */
public enum OrderStatus {
    PENDING_PAYMENT, PAID, PREPARING, READY, OUT_FOR_DELIVERY, COMPLETED, EXPIRED, CANCELLED, REFUNDED;

    static final String PICKUP = "PICKUP";
    static final String DELIVERY = "DELIVERY";

    private static final Set<OrderStatus> REFUNDABLE = Set.of(PAID, PREPARING, READY, COMPLETED);

    /** Langkah berikutnya yang boleh dilakukan toko; kosong bila tidak ada. */
    OrderStatus nextInStore(String fulfillment) {
        return switch (this) {
            case PAID -> PREPARING;
            case PREPARING -> READY;
            case READY -> DELIVERY.equals(fulfillment) ? OUT_FOR_DELIVERY : COMPLETED;
            case OUT_FOR_DELIVERY -> COMPLETED;
            default -> null;
        };
    }

    /** Barang keluar dari rak: diambil pembeli, atau dibawa kurir. */
    boolean handsOver(String fulfillment) {
        return this == (DELIVERY.equals(fulfillment) ? OUT_FOR_DELIVERY : COMPLETED);
    }

    void requireRefundable() {
        if (this == OUT_FOR_DELIVERY) {
            throw new ResourceConflictException("Pesanan sedang diantar. Ajukan pengembalian setelah barang diterima");
        }
        if (!REFUNDABLE.contains(this)) {
            throw new ResourceConflictException("Pesanan ini tidak bisa dikembalikan");
        }
    }
}
