package com.kiosq.zledger.order;

/**
 * Batas waktu bayar sudah lewat.
 */
public class OrderExpiredException extends RuntimeException {

    OrderExpiredException() {
        super("Batas waktu bayar pesanan ini sudah lewat. Silakan pesan lagi");
    }
}
