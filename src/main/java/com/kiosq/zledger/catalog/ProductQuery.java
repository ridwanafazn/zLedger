package com.kiosq.zledger.catalog;

import java.util.Set;

/**
 * Saringan daftar produk.
 *
 * @param status {@code null} berarti semua status
 * @param skus   barang satuan yang dijual di satu toko; {@code null} berarti tanpa batas toko. Paket ikut tampil
 *               bila semua isinya ada di sini.
 */
public record ProductQuery(String category, String q, String status, Set<String> skus, int page, int size) {

    static final int DEFAULT_SIZE = 24;

    public ProductQuery {
        category = blankToNull(category);
        q = blankToNull(q);
        page = Math.max(page, 0);
        size = Math.min(Math.max(size, 1), 100);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
