package com.kiosq.zledger.catalog;

import com.kiosq.zledger.dto.PageResponse;

import java.util.Collection;
import java.util.Map;
import java.util.Optional;

/**
 * Satu-satunya pintu modul lain ke katalog (ADR-011).
 */
public interface CatalogPort extends CatalogItems {

    PageResponse<ProductResponse> browse(ProductQuery query);

    /** Produk dengan status apa pun. */
    Optional<ProductResponse> find(String sku);

    /** Produk aktif langsung dari database, tanpa cache: harga pesanan tidak boleh basi. */
    Map<String, ProductResponse> forSale(Collection<String> skus);
}
