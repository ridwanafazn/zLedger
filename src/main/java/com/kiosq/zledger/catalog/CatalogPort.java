package com.kiosq.zledger.catalog;

import com.kiosq.zledger.dto.PageResponse;

import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Satu-satunya pintu modul lain ke katalog (ADR-011).
 */
public interface CatalogPort {

    record Item(String sku, String name, String unit, boolean bundle) {
    }

    PageResponse<ProductResponse> browse(ProductQuery query);

    /** Produk dengan status apa pun. */
    Optional<ProductResponse> find(String sku);

    /** Produk aktif langsung dari database, tanpa cache: harga pesanan tidak boleh basi. */
    Map<String, ProductResponse> forSale(Collection<String> skus);

    /** Nama dan jenis untuk SKU yang ada; SKU tak dikenal tidak ikut. */
    Map<String, Item> items(Collection<String> skus);

    /** SKU barang satuan yang nama atau SKU-nya memuat {@code q}. */
    Set<String> matching(String q);
}
