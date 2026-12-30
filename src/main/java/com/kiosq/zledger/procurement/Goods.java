package com.kiosq.zledger.procurement;

import com.kiosq.zledger.catalog.CatalogItems;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** Barang yang boleh dibeli dan dikirim: barang satuan di katalog. Isi paket dirakit di pesanan, bukan di gudang. */
final class Goods {

    private Goods() {
    }

    static Map<String, String> names(CatalogItems catalog, List<String> skus) {
        Map<String, CatalogItems.Item> items = catalog.items(skus);
        for (String sku : skus) {
            if (!items.containsKey(sku) || items.get(sku).bundle()) {
                throw new IllegalArgumentException("Hanya barang satuan yang ada di katalog: " + sku);
            }
        }
        if (items.size() != skus.size()) {
            throw new IllegalArgumentException("Satu barang hanya boleh satu baris");
        }
        return items.values().stream().collect(Collectors.toMap(CatalogItems.Item::sku, CatalogItems.Item::name));
    }
}
