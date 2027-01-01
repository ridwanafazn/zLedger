package com.kiosq.zledger.catalog;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.ElasticsearchException;
import co.elastic.clients.elasticsearch._types.FieldValue;
import co.elastic.clients.elasticsearch._types.SortOrder;
import co.elastic.clients.elasticsearch._types.VersionType;
import co.elastic.clients.elasticsearch._types.query_dsl.BoolQuery;
import co.elastic.clients.elasticsearch._types.query_dsl.Operator;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import co.elastic.clients.elasticsearch.core.BulkRequest;
import co.elastic.clients.elasticsearch.core.BulkResponse;
import co.elastic.clients.elasticsearch.core.SearchResponse;
import co.elastic.clients.elasticsearch.core.search.Hit;
import co.elastic.clients.elasticsearch.indices.update_aliases.Action;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Indeks pencarian produk di Elasticsearch. Hanya salinan: yang ditampilkan ke pembeli tetap dibaca dari PostgreSQL.
 * Dibaca dan ditulis lewat alias, supaya indeks baru bisa disiapkan tanpa menghentikan pencarian.
 */
@Component
@ConditionalOnProperty(name = "app.search.enabled", havingValue = "true")
@RequiredArgsConstructor
class ProductIndex {

    static final String ALIAS = "products";
    private static final int CONFLICT = 409;
    private static final int NOT_FOUND = 404;

    private final ElasticsearchClient client;

    record Found(List<String> skus, long total) {
    }

    record Entry(String sku, String name, String category, String kind, String status, List<String> components,
                 int componentCount) {

        static Entry of(String sku, String name, String category, String kind, String status, List<String> components) {
            return new Entry(sku, name, category, kind, status, components, components.size());
        }
    }

    record Versioned(Entry entry, long version) {
    }

    /** Toleran salah ketik satu dua huruf, dan cocok sejak huruf-huruf awal sebuah kata. */
    Found search(ProductQuery query) {
        BoolQuery.Builder bool = new BoolQuery.Builder()
                .should(text("name", query.q(), "AUTO", 1))
                .should(text("name.start", query.q(), null, 2))
                .should(text("name", query.q(), null, 4))
                .should(text("sku.words", query.q(), null, 2))
                .minimumShouldMatch("1");
        if (query.status() != null) {
            bool.filter(term("status", query.status()));
        }
        if (query.category() != null) {
            bool.filter(term("category", query.category()));
        }
        if (query.skus() != null) {
            bool.filter(soldIn(query.skus()));
        }
        return call(() -> {
            SearchResponse<Void> response = client.search(s -> s.index(ALIAS).query(bool.build()._toQuery())
                    .from(query.page() * query.size()).size(query.size()).source(source -> source.fetch(false))
                    .trackTotalHits(t -> t.enabled(true))
                    .sort(o -> o.score(score -> score.order(SortOrder.Desc)))
                    .sort(o -> o.field(f -> f.field("sku").order(SortOrder.Asc))), Void.class);
            return new Found(response.hits().hits().stream().map(Hit::id).toList(),
                    response.hits().total() == null ? 0 : response.hits().total().value());
        });
    }

    private static Query text(String field, String q, String fuzziness, float boost) {
        return Query.of(b -> b.match(m -> {
            m.field(field).query(q).operator(Operator.And).boost(boost);
            // Huruf pertama harus benar; tanpa itu "gula" juga menemukan "cula" dan "bula".
            return fuzziness == null ? m : m.fuzziness(fuzziness).prefixLength(1);
        }));
    }

    private static Query term(String field, String value) {
        return Query.of(b -> b.term(t -> t.field(field).value(value)));
    }

    /** Barang satuan yang ada di toko, dan paket yang semua isinya ada di toko. */
    private static Query soldIn(Set<String> skus) {
        List<String> sorted = skus.stream().sorted().toList();
        return Query.of(b -> b.bool(any -> any.minimumShouldMatch("1")
                .should(s -> s.terms(t -> t.field("sku").terms(v -> v.value(sorted.stream()
                        .map(FieldValue::of).toList()))))
                .should(s -> s.termsSet(t -> t.field("components").terms(sorted.stream()
                        .map(FieldValue::of).toList())
                        .minimumShouldMatchField("componentCount")))));
    }

    boolean exists() {
        return call(() -> client.indices().existsAlias(a -> a.name(ALIAS)).value());
    }

    /** Versi yang lebih lama dari isi indeks diabaikan, jadi urutan dan pengulangan event tidak berpengaruh. */
    void put(Entry entry, long version) {
        try {
            call(() -> client.index(i -> i.index(ALIAS).requireAlias(true).id(entry.sku())
                    .version(version).versionType(VersionType.ExternalGte).document(entry)));
        } catch (ElasticsearchException ex) {
            // 404: indeksnya belum pernah dibuat. Pembuatannya membaca seluruh katalog, termasuk perubahan ini.
            if (ex.status() != CONFLICT && ex.status() != NOT_FOUND) {
                throw ex;
            }
        }
    }

    String create(String suffix) {
        String index = ALIAS + "-" + suffix;
        call(() -> {
            try (InputStream settings = ProductIndex.class.getResourceAsStream("/search/products.json")) {
                return client.indices().create(c -> c.index(index).withJson(settings));
            }
        });
        return index;
    }

    void putAll(String index, List<Versioned> entries) {
        if (entries.isEmpty()) {
            return;
        }
        BulkRequest.Builder bulk = new BulkRequest.Builder();
        entries.forEach(e -> bulk.operations(o -> o.index(i -> i.index(index).id(e.entry().sku()).version(e.version())
                .versionType(VersionType.ExternalGte).document(e.entry()))));
        BulkResponse response = call(() -> client.bulk(bulk.build()));
        response.items().stream().filter(item -> item.error() != null && item.status() != CONFLICT).findFirst()
                .ifPresent(item -> {
                    throw new IllegalStateException("Produk " + item.id() + " gagal diindeks: " + item.error().reason());
                });
    }

    /** Pencarian berpindah ke indeks ini dalam satu langkah, lalu indeks lamanya dihapus. */
    void activate(String index) {
        call(() -> {
            client.indices().refresh(r -> r.index(index));
            List<String> old = new ArrayList<>(client.indices().get(g -> g.index(ALIAS + "-*")).indices().keySet());
            old.remove(index);
            List<Action> actions = new ArrayList<>();
            actions.add(Action.of(a -> a.add(add -> add.index(index).alias(ALIAS))));
            old.forEach(name -> actions.add(Action.of(a -> a.removeIndex(r -> r.index(name)))));
            return client.indices().updateAliases(u -> u.actions(actions));
        });
    }

    void dropUnlessActive(String index) {
        call(() -> client.indices().existsAlias(a -> a.name(ALIAS).index(index)).value()
                ? null : client.indices().delete(d -> d.index(index).ignoreUnavailable(true)));
    }

    private interface Call<T> {
        T run() throws IOException;
    }

    private static <T> T call(Call<T> call) {
        try {
            return call.run();
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }
}
