package com.kiosq.zledger.catalog;

import java.math.BigDecimal;
import java.util.List;

/**
 * Satu produk di katalog. {@code components} hanya terisi untuk paket.
 */
public record ProductResponse(String sku, String name, String category, String unit, BigDecimal price,
                              String imageUrl, String imageFit, String kind, String status, long version,
                              List<Component> components) {

    public static final String BUNDLE = "BUNDLE";
    public static final String ACTIVE = "ACTIVE";

    public record Component(String sku, String name, String unit, int quantity) {
    }

    ProductResponse withComponents(List<Component> parts) {
        return new ProductResponse(sku, name, category, unit, price, imageUrl, imageFit, kind, status, version, parts);
    }
}
