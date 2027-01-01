package com.kiosq.zledger.catalog;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

/**
 * SQL katalog. Hanya dipakai di modul ini.
 */
@Repository
@RequiredArgsConstructor
class ProductRepository {

    private static final String COLUMNS =
            "sku, name, category, unit, price, image_url, image_fit, kind, status, version";

    record Page(List<ProductResponse> content, long total) {
    }

    private final JdbcClient jdbc;

    Page browse(ProductQuery query) {
        StringBuilder where = new StringBuilder(" WHERE TRUE");
        Map<String, Object> params = new HashMap<>();
        if (query.status() != null) {
            // Ditulis tetap, bukan parameter, supaya partial index bisa dipakai.
            where.append(ProductResponse.ACTIVE.equals(query.status())
                    ? " AND p.status = 'ACTIVE'" : " AND p.status = 'INACTIVE'");
        }
        if (query.category() != null) {
            where.append(" AND p.category = :category");
            params.put("category", query.category());
        }
        if (query.q() != null) {
            where.append(" AND (p.name ILIKE :q OR p.sku ILIKE :q)");
            params.put("q", like(query.q()));
        }
        if (query.skus() != null) {
            // unnest, bukan "= ANY(:skus)": rencana kueri yang dipakai ulang mencocokkan array satu per satu, sehingga
            // 1.000 SKU melawan 5.000 produk memakan 140 ms, bukan 2 ms.
            where.append("""
                     AND (p.sku IN (SELECT unnest(:skus)) OR (p.kind = 'BUNDLE' AND NOT EXISTS (
                         SELECT 1 FROM product_components c
                          WHERE c.bundle_sku = p.sku AND c.component_sku NOT IN (SELECT unnest(:skus)))))
                    """);
            params.put("skus", query.skus().toArray(String[]::new));
        }
        params.put("size", query.size());
        params.put("offset", (long) query.page() * query.size());
        String order = " ORDER BY (p.image_url IS NULL), p.name, p.sku LIMIT :size OFFSET :offset";
        if (query.q() != null) {
            // Pencarian teks memindai seluruh katalog, jadi total dihitung dalam pemindaian yang sama.
            AtomicLong counted = new AtomicLong();
            List<ProductResponse> content = jdbc.sql("SELECT " + COLUMNS + ", count(*) OVER () AS total FROM products p"
                    + where + order).params(params).query((rs, row) -> {
                        counted.set(rs.getLong("total"));
                        return map(rs, row);
                    }).list();
            if (!content.isEmpty() || query.page() == 0) {
                return new Page(withComponents(content), counted.get());
            }
        }
        // Tanpa pencarian, indeks berhenti setelah satu halaman; total dihitung terpisah.
        long total = jdbc.sql("SELECT count(*) FROM products p" + where).params(params).query(Long.class).single();
        List<ProductResponse> content = jdbc.sql("SELECT " + COLUMNS + " FROM products p" + where + order)
                .params(params).query(ProductRepository::map).list();
        return new Page(withComponents(content), total);
    }

    /** Termasuk yang tidak aktif. */
    List<ProductResponse> findAll(Collection<String> skus) {
        return withComponents(select(skus, ""));
    }

    /** Menurut urutan SKU, mulai setelah {@code after}. */
    List<ProductResponse> changedSince(Instant since, String after, int limit) {
        return withComponents(jdbc.sql("SELECT " + COLUMNS + " FROM products WHERE sku > :after AND updated_at >= :since"
                        + " ORDER BY sku LIMIT :limit")
                .param("after", after).param("since", Timestamp.from(since)).param("limit", limit)
                .query(ProductRepository::map).list());
    }

    /** Dikunci menurut urutan SKU, supaya dua perubahan paket tidak saling menunggu. */
    List<ProductResponse> findAllForUpdate(Collection<String> skus) {
        return withComponents(select(skus, " ORDER BY sku FOR UPDATE"));
    }

    private List<ProductResponse> select(Collection<String> skus, String suffix) {
        if (skus.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("SELECT " + COLUMNS + " FROM products WHERE sku = ANY(:skus)" + suffix)
                .param("skus", skus.toArray(String[]::new)).query(ProductRepository::map).list();
    }

    List<String> matching(String q) {
        return jdbc.sql("SELECT sku FROM products WHERE kind = 'SIMPLE' AND (name ILIKE :q OR sku ILIKE :q)")
                .param("q", like(q)).query(String.class).list();
    }

    List<String> activeBundlesUsing(String sku) {
        return jdbc.sql("""
                SELECT p.name FROM product_components c JOIN products p ON p.sku = c.bundle_sku
                 WHERE c.component_sku = :sku AND p.status = 'ACTIVE' ORDER BY p.name
                """).param("sku", sku).query(String.class).list();
    }

    /** @return false bila SKU sudah dipakai */
    boolean insert(ProductResponse product, List<ProductCreateRequest.Part> parts) {
        int inserted = jdbc.sql("""
                INSERT INTO products (sku, name, category, unit, price, image_url, image_fit, kind)
                VALUES (:sku, :name, :category, :unit, :price, :imageUrl, :imageFit, :kind)
                ON CONFLICT (sku) DO NOTHING
                """).paramSource(product).update();
        if (inserted == 0) {
            return false;
        }
        for (ProductCreateRequest.Part part : parts) {
            jdbc.sql("INSERT INTO product_components (bundle_sku, component_sku, quantity) VALUES (?, ?, ?)")
                    .params(product.sku(), part.sku(), part.quantity()).update();
        }
        return true;
    }

    void update(ProductResponse product) {
        jdbc.sql("""
                UPDATE products SET name = :name, category = :category, unit = :unit, price = :price,
                       image_url = :imageUrl, image_fit = :imageFit, status = :status,
                       version = version + 1, updated_at = now()
                 WHERE sku = :sku
                """).paramSource(product).update();
    }

    private List<ProductResponse> withComponents(List<ProductResponse> products) {
        String[] bundles = products.stream().filter(p -> ProductResponse.BUNDLE.equals(p.kind()))
                .map(ProductResponse::sku).toArray(String[]::new);
        if (bundles.length == 0) {
            return products;
        }
        record Row(String bundle, ProductResponse.Component component) {
        }
        Map<String, List<ProductResponse.Component>> parts = jdbc.sql("""
                        SELECT c.bundle_sku, p.sku, p.name, p.unit, c.quantity
                          FROM product_components c JOIN products p ON p.sku = c.component_sku
                         WHERE c.bundle_sku = ANY(:bundles) ORDER BY p.name
                        """).param("bundles", bundles)
                .query((rs, n) -> new Row(rs.getString(1), new ProductResponse.Component(
                        rs.getString(2), rs.getString(3), rs.getString(4), rs.getInt(5))))
                .list().stream()
                .collect(Collectors.groupingBy(Row::bundle, Collectors.mapping(Row::component, Collectors.toList())));
        return products.stream()
                .map(product -> product.withComponents(parts.getOrDefault(product.sku(), List.of()))).toList();
    }

    private static ProductResponse map(ResultSet rs, int row) throws SQLException {
        BigDecimal price = rs.getBigDecimal("price").setScale(0, RoundingMode.UNNECESSARY);
        return new ProductResponse(rs.getString("sku"), rs.getString("name"), rs.getString("category"),
                rs.getString("unit"), price, rs.getString("image_url"), rs.getString("image_fit"),
                rs.getString("kind"), rs.getString("status"), rs.getLong("version"), List.of());
    }

    private static String like(String q) {
        return "%" + q.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
    }
}
