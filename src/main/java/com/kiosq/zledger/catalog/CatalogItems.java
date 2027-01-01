package com.kiosq.zledger.catalog;

import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.PostExchange;

import java.util.Collection;
import java.util.Map;
import java.util.Set;

/**
 * Bagian katalog yang dipakai modul stok dan pembelian, yang bisa berjalan di service lain (ADR-013).
 */
public interface CatalogItems {

    record Item(String sku, String name, String unit, boolean bundle) {
    }

    /** Nama dan jenis untuk SKU yang ada; SKU tak dikenal tidak ikut. */
    @PostExchange("/internal/catalog/items")
    Map<String, Item> items(@RequestBody Collection<String> skus);

    /** SKU barang satuan yang nama atau SKU-nya memuat {@code q}. */
    @GetExchange("/internal/catalog/matching")
    Set<String> matching(@RequestParam String q);
}
