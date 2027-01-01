package com.kiosq.zledger.catalog;

import com.kiosq.zledger.domain.events.ProductChangedEvent;
import com.kiosq.zledger.infrastructure.db.Dialect;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Pencarian lewat {@link ProductIndex}, yang diisi dari Kafka dan bisa dibangun ulang kapan saja (ADR-016).
 */
@Service
@ConditionalOnProperty(name = "app.search.enabled", havingValue = "true")
@RequiredArgsConstructor
@Slf4j
class ProductSearch {

    /** Elasticsearch hanya melayani 10.000 hasil pertama; halaman sejauh itu dilayani PostgreSQL. */
    private static final int MAX_RESULTS = 10_000;
    private static final int BATCH = 500;
    /** Setelah gagal, pencarian langsung ke PostgreSQL selama ini, bukan menunggu batas waktu di setiap permintaan. */
    private static final Duration PAUSE = Duration.ofSeconds(15);
    /** Transaksi yang dimulai sebelum salinan awal dan selesai sesudahnya memakai jam mulainya. */
    private static final Duration OVERLAP = Duration.ofMinutes(1);

    private final ProductIndex index;
    private final ProductRepository repository;
    private final Dialect dialect;
    private final TransactionTemplate transaction;
    private final ObjectMapper objectMapper;
    private volatile Instant pausedUntil = Instant.MIN;
    /** Ada perubahan yang gagal masuk indeks. */
    private volatile boolean incomplete;

    /** @return kosong bila harus dijawab PostgreSQL */
    Optional<ProductIndex.Found> search(ProductQuery query) {
        if ((long) (query.page() + 1) * query.size() > MAX_RESULTS || Instant.now().isBefore(pausedUntil)) {
            return Optional.empty();
        }
        try {
            return Optional.of(index.search(query));
        } catch (RuntimeException ex) {
            pausedUntil = Instant.now().plus(PAUSE);
            log.warn("Pencarian dijawab PostgreSQL selama {} detik: {}", PAUSE.toSeconds(), ex.toString());
            return Optional.empty();
        }
    }

    @KafkaListener(id = "product-search", idIsGroup = false, topics = ProductChangedEvent.TOPIC)
    void productChanged(@Payload String payload, Acknowledgment acknowledgment) {
        ProductChangedEvent event = objectMapper.readValue(payload, ProductChangedEvent.class);
        try {
            index.put(ProductIndex.Entry.of(event.sku(), event.name(), event.category(), event.kind(), event.status(),
                    event.components()), event.version());
        } catch (RuntimeException ex) {
            incomplete = true;
            throw ex;
        }
        acknowledgment.acknowledge();
    }

    /** Membuat indeks pertama, dan memperbaikinya setelah Elasticsearch sempat mati. */
    @Scheduled(initialDelayString = "${app.search.check-interval-ms:30000}",
            fixedDelayString = "${app.search.check-interval-ms:30000}")
    void repair() {
        try {
            if (incomplete || !index.exists()) {
                rebuild();
            }
        } catch (RuntimeException ex) {
            log.warn("Indeks pencarian belum bisa diperbaiki: {}", ex.toString());
        }
    }

    /**
     * Menyalin seluruh katalog ke indeks baru, menukarnya, lalu mengulang yang berubah selama penyalinan. Perubahan
     * sesudah penukaran sampai lewat Kafka. Pencarian tetap memakai indeks lama sampai yang baru siap.
     *
     * @return jumlah produk
     */
    int rebuild() {
        Integer copied = transaction.execute(status -> {
            dialect.lock("search-rebuild");
            incomplete = false;
            Instant since = Instant.now().minus(OVERLAP);
            String fresh = index.create(UUID.randomUUID().toString());
            try {
                int count = copy(fresh, Instant.EPOCH);
                index.activate(fresh);
                copy(fresh, since);
                return count;
            } catch (RuntimeException ex) {
                incomplete = true;
                discard(fresh);
                throw ex;
            }
        });
        pausedUntil = Instant.MIN;
        log.info("Indeks pencarian dibangun ulang: {} produk", copied);
        return copied == null ? 0 : copied;
    }

    private int copy(String target, Instant changedSince) {
        int copied = 0;
        String after = "";
        List<ProductResponse> batch;
        do {
            batch = repository.changedSince(changedSince, after, BATCH);
            index.putAll(target, batch.stream().map(p -> new ProductIndex.Versioned(ProductIndex.Entry.of(p.sku(), p.name(),
                    p.category(), p.kind(), p.status(), skus(p)), p.version())).toList());
            copied += batch.size();
            after = batch.isEmpty() ? after : batch.getLast().sku();
        } while (batch.size() == BATCH);
        return copied;
    }

    static List<String> skus(ProductResponse product) {
        return product.components().stream().map(ProductResponse.Component::sku).toList();
    }

    /** Yang sudah aktif dibiarkan: isinya lengkap sampai penukaran, sisanya diperbaiki putaran berikutnya. */
    private void discard(String target) {
        try {
            index.dropUnlessActive(target);
        } catch (RuntimeException ex) {
            log.warn("Indeks {} belum terhapus; dibersihkan saat pembangunan ulang berikutnya", target);
        }
    }
}
