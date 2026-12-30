package com.kiosq.zledger.order;

import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * Keputusan admin.
 *
 * @param restock SKU pesanan yang kembali ke rak. Hanya berarti bila barangnya sudah diserahkan; sebelum itu stoknya
 *                selalu kembali.
 */
public record RefundDecision(@Size(max = 255, message = "Catatan maksimal 255 karakter") String note,
                             List<String> restock) {

    static final RefundDecision EMPTY = new RefundDecision(null, null);

    boolean restocks(String sku) {
        return restock != null && restock.contains(sku);
    }
}
