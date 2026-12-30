package com.kiosq.zledger.storefront;

import com.kiosq.zledger.catalog.CatalogPort;
import com.kiosq.zledger.catalog.ProductQuery;
import com.kiosq.zledger.catalog.ProductResponse;
import com.kiosq.zledger.domain.enums.LocationType;
import com.kiosq.zledger.dto.LocationResponse;
import com.kiosq.zledger.dto.PageResponse;
import com.kiosq.zledger.inventory.StockPort;
import com.kiosq.zledger.service.LocationService;
import jakarta.persistence.EntityNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Menggabungkan katalog dengan stok lewat port masing-masing. Data produk boleh dari cache; stok selalu dibaca baru.
 */
@Service
@RequiredArgsConstructor
class ShelfService {

    private final CatalogPort catalog;
    private final StockPort stock;
    private final LocationService locations;

    PageResponse<ShelfProduct> browse(String category, String q, String status, UUID locationId, int page, int size) {
        Set<String> skus = null;
        if (locationId != null) {
            locations.requireActive(locationId);
            skus = stock.assortment(locationId);
        }
        PageResponse<ProductResponse> products =
                catalog.browse(new ProductQuery(category, q, status, skus, page, size));
        Map<String, Integer> available = locationId == null ? Map.of()
                : stock.available(locationId, stockedSkus(products.getContent()));
        return PageResponse.<ShelfProduct>builder()
                .content(products.getContent().stream()
                        .map(product -> new ShelfProduct(product, availability(product, available))).toList())
                .page(products.getPage())
                .build();
    }

    ShelfProduct get(String sku, UUID locationId, boolean includeInactive) {
        ProductResponse product = find(sku, includeInactive);
        if (locationId == null) {
            return new ShelfProduct(product, null);
        }
        locations.requireActive(locationId);
        return new ShelfProduct(product,
                availability(product, stock.available(locationId, stockedSkus(List.of(product)))));
    }

    /** Toko yang menjual produk ini: yang tersedia lebih dulu, lalu menurut nama. */
    PageResponse<StoreAvailability> stores(String sku, String q, int page, int size) {
        ProductResponse product = find(sku, false);
        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), 100);
        Map<UUID, Map<String, Integer>> available = stock.available(stockedSkus(List.of(product)));
        List<StoreAvailability> stores = locations.active(LocationType.STORE, q).stream()
                .map(store -> new StoreAvailability(store,
                        availability(product, available.getOrDefault(store.id(), Map.of()))))
                .filter(store -> store.availability() != null)
                .sorted(Comparator.comparing(StoreAvailability::availability)
                        .thenComparing(StoreAvailability::location, Comparator.comparing(LocationResponse::name)
                                .thenComparing(LocationResponse::code)))
                .toList();
        List<StoreAvailability> content = stores.stream()
                .skip((long) safePage * safeSize).limit(safeSize).toList();
        int pages = (stores.size() + safeSize - 1) / safeSize;
        return PageResponse.<StoreAvailability>builder().content(content)
                .page(PageResponse.PageMetadata.builder()
                        .number(safePage).size(safeSize).totalElements(stores.size()).totalPages(pages)
                        .first(safePage == 0).last(safePage + 1 >= pages).numberOfElements(content.size()).build())
                .build();
    }

    private ProductResponse find(String sku, boolean includeInactive) {
        return catalog.find(sku)
                .filter(product -> includeInactive || ProductResponse.ACTIVE.equals(product.status()))
                .orElseThrow(() -> new EntityNotFoundException("Produk tidak ditemukan: " + sku));
    }

    /** Paket tidak punya stok sendiri; yang dilihat stok isinya. */
    private static Set<String> stockedSkus(List<ProductResponse> products) {
        Set<String> skus = new HashSet<>();
        for (ProductResponse product : products) {
            if (product.components().isEmpty()) {
                skus.add(product.sku());
            } else {
                product.components().forEach(part -> skus.add(part.sku()));
            }
        }
        return skus;
    }

    private static Availability availability(ProductResponse product, Map<String, Integer> available) {
        if (product.components().isEmpty()) {
            Integer left = available.get(product.sku());
            return left == null ? null : Availability.of(left);
        }
        int complete = Integer.MAX_VALUE;
        for (ProductResponse.Component part : product.components()) {
            Integer left = available.get(part.sku());
            if (left == null) {
                return null;
            }
            complete = Math.min(complete, left / part.quantity());
        }
        return Availability.of(complete);
    }
}
