package com.kiosq.zledger.catalog;

import com.kiosq.zledger.domain.events.ProductChangedEvent;
import com.kiosq.zledger.dto.PageResponse;
import com.kiosq.zledger.infrastructure.ResourceConflictException;
import com.kiosq.zledger.infrastructure.outbox.OutboxService;
import jakarta.persistence.EntityNotFoundException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Aturan katalog dan implementasi {@link CatalogPort}.
 */
@Service
@Slf4j
class ProductService implements CatalogPort {

    private static final int CACHED_PAGES = 20;

    private final ProductRepository repository;
    private final CatalogCache cache;
    private final OutboxService outbox;
    /** Kosong bila Elasticsearch tidak dipasang. */
    private final Optional<ProductSearch> search;
    private final List<String> imageSources;

    ProductService(ProductRepository repository, CatalogCache cache, OutboxService outbox,
                   Optional<ProductSearch> search, @Value("${app.catalog.image-sources}") List<String> imageSources) {
        this.repository = repository;
        this.cache = cache;
        this.outbox = outbox;
        this.search = search;
        this.imageSources = List.copyOf(imageSources);
    }

    /** Bentuk tetap untuk JSON di Redis; {@link PageResponse} generik tidak bisa dibaca balik tanpa petunjuk tipe. */
    record CachedPage(List<ProductResponse> content, long total) {
    }

    @Override
    public PageResponse<ProductResponse> browse(ProductQuery query) {
        CachedPage page = cacheable(query) ? cache.get(key(query), CachedPage.class, () -> load(query)) : load(query);
        int pages = (int) ((page.total() + query.size() - 1) / query.size());
        return PageResponse.<ProductResponse>builder()
                .content(page.content())
                .page(PageResponse.PageMetadata.builder()
                        .number(query.page()).size(query.size())
                        .totalElements(page.total()).totalPages(pages)
                        .first(query.page() == 0).last(query.page() + 1 >= pages)
                        .numberOfElements(page.content().size())
                        .build())
                .build();
    }

    /**
     * Redis juga menyimpan idempotency dan pencabutan token, dan menolak tulisan saat penuh. Karena itu isi cache
     * dibatasi: halaman pertama tiap toko (yang paling sering dibuka) dan daftar yang tidak bergantung pada toko.
     */
    private static boolean cacheable(ProductQuery query) {
        if (query.q() != null || query.category() != null || !ProductResponse.ACTIVE.equals(query.status())
                || query.size() != ProductQuery.DEFAULT_SIZE) {
            return false;
        }
        return query.page() < (query.skus() == null ? CACHED_PAGES : 1);
    }

    private CachedPage load(ProductQuery query) {
        if (query.q() != null) {
            Optional<ProductIndex.Found> found = search.flatMap(s -> s.search(query));
            if (found.isPresent()) {
                return new CachedPage(inOrder(found.get().skus(), query), found.get().total());
            }
        }
        ProductRepository.Page page = repository.browse(query);
        return new CachedPage(page.content(), page.total());
    }

    /** Harga dan status dibaca dari PostgreSQL; yang baru saja dihentikan tetapi masih di indeks tidak ikut tampil. */
    private List<ProductResponse> inOrder(List<String> skus, ProductQuery query) {
        Map<String, ProductResponse> products = repository.findAll(skus).stream()
                .collect(Collectors.toMap(ProductResponse::sku, Function.identity()));
        return skus.stream().map(products::get).filter(Objects::nonNull)
                .filter(p -> query.status() == null || query.status().equals(p.status())).toList();
    }

    /** Daftar barang toko diwakili sidik isinya: toko dengan barang yang sama berbagi cache. */
    private static String key(ProductQuery query) {
        String shelf = query.skus() == null ? "all" : Fingerprint.of(query.skus());
        return "list:%s:%d".formatted(shelf, query.page());
    }

    @Override
    public Optional<ProductResponse> find(String sku) {
        if (!sku.matches(ProductCreateRequest.SKU)) {
            return Optional.empty();
        }
        return Optional.ofNullable(cache.get("sku:" + sku, ProductResponse.class,
                () -> repository.findAll(List.of(sku)).stream().findFirst().orElse(null)));
    }

    @Override
    public Map<String, ProductResponse> forSale(Collection<String> skus) {
        return repository.findAll(skus).stream().filter(p -> ProductResponse.ACTIVE.equals(p.status()))
                .collect(Collectors.toMap(ProductResponse::sku, Function.identity()));
    }

    @Override
    public Map<String, Item> items(Collection<String> skus) {
        return repository.findAll(skus).stream().collect(Collectors.toMap(ProductResponse::sku,
                p -> new Item(p.sku(), p.name(), p.unit(), ProductResponse.BUNDLE.equals(p.kind()))));
    }

    @Override
    public Set<String> matching(String q) {
        return Set.copyOf(repository.matching(q.trim()));
    }

    @Transactional
    public ProductResponse create(ProductCreateRequest request) {
        List<ProductCreateRequest.Part> parts = Objects.requireNonNullElse(request.components(), List.of());
        requireSellableParts(request.sku(), parts.stream().map(ProductCreateRequest.Part::sku).toList());
        ProductResponse product = new ProductResponse(request.sku(), request.name().trim(), request.category(),
                request.unit().trim(), request.price(), image(request.imageUrl()),
                Objects.requireNonNullElse(request.imageFit(), "COVER"),
                parts.isEmpty() ? "SIMPLE" : ProductResponse.BUNDLE, ProductResponse.ACTIVE, 0, List.of());
        if (!repository.insert(product, parts)) {
            throw new ResourceConflictException("SKU " + request.sku() + " sudah dipakai produk lain");
        }
        cache.invalidateAfterCommit();
        log.info("Produk dibuat: {}", product.sku());
        return published(product.sku());
    }

    @Transactional
    public ProductResponse update(String sku, ProductUpdateRequest request) {
        ProductResponse current = repository.findAllForUpdate(List.of(sku)).stream().findFirst()
                .orElseThrow(() -> new EntityNotFoundException("Produk tidak ditemukan: " + sku));
        if (current.version() != request.version()) {
            throw new ResourceConflictException("Produk ini baru saja diubah orang lain. Muat ulang lalu coba lagi");
        }
        String status = Objects.requireNonNullElse(request.status(), current.status());
        if (!status.equals(current.status())) {
            requireStatusAllowed(current, status);
        }
        repository.update(new ProductResponse(sku,
                request.name() == null ? current.name() : request.name().trim(),
                Objects.requireNonNullElse(request.category(), current.category()),
                request.unit() == null ? current.unit() : request.unit().trim(),
                Objects.requireNonNullElse(request.price(), current.price()),
                request.imageUrl() == null ? current.imageUrl() : image(request.imageUrl()),
                Objects.requireNonNullElse(request.imageFit(), current.imageFit()),
                current.kind(), status, current.version(), List.of()));
        cache.invalidateAfterCommit();
        return published(sku);
    }

    private ProductResponse published(String sku) {
        ProductResponse product = repository.findAll(List.of(sku)).getFirst();
        outbox.enqueue(ProductChangedEvent.TOPIC, "PRODUCT", sku, ProductChangedEvent.TYPE,
                new ProductChangedEvent(sku, product.version(), product.name(), product.category(), product.unit(),
                        product.price(), product.kind(), product.status(),
                        product.components().stream().map(ProductResponse.Component::sku).toList(), Instant.now()));
        return product;
    }

    private void requireStatusAllowed(ProductResponse product, String status) {
        if (ProductResponse.ACTIVE.equals(status)) {
            requireSellableParts(product.sku(),
                    product.components().stream().map(ProductResponse.Component::sku).toList());
            return;
        }
        List<String> bundles = repository.activeBundlesUsing(product.sku());
        if (!bundles.isEmpty()) {
            throw new ResourceConflictException("Masih menjadi isi " + String.join(", ", bundles)
                    + ". Hentikan paketnya dulu");
        }
    }

    /** Isi paket dikunci, supaya tidak dihentikan bersamaan dengan paket yang sedang dibuat. */
    private void requireSellableParts(String bundle, List<String> skus) {
        if (skus.isEmpty()) {
            return;
        }
        if (new TreeSet<>(skus).size() != skus.size()) {
            throw new IllegalArgumentException("Isi paket tidak boleh berulang");
        }
        Map<String, ProductResponse> found = repository.findAllForUpdate(skus).stream()
                .collect(Collectors.toMap(ProductResponse::sku, Function.identity()));
        for (String sku : skus) {
            ProductResponse part = found.get(sku);
            if (part == null || ProductResponse.BUNDLE.equals(part.kind()) || sku.equals(bundle)) {
                throw new IllegalArgumentException("Isi paket harus barang satuan yang ada: " + sku);
            }
            if (!ProductResponse.ACTIVE.equals(part.status())) {
                throw new IllegalArgumentException("Isi paket sedang dihentikan: " + part.name());
            }
        }
    }

    /** Hanya sumber yang juga dibuka di frontend; alamat lain tidak akan bisa ditampilkan. */
    private String image(String url) {
        if (url == null || url.isBlank()) {
            return null;
        }
        String trimmed = url.trim();
        if (trimmed.contains("..") || trimmed.chars().anyMatch(c -> c <= ' ')
                || imageSources.stream().noneMatch(trimmed::startsWith)) {
            throw new IllegalArgumentException("Foto harus berasal dari " + String.join(" atau ", imageSources));
        }
        return trimmed;
    }
}
