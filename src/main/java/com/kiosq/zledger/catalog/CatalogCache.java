package com.kiosq.zledger.catalog;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.function.Supplier;

/**
 * Cache katalog di Redis. Setiap kunci memuat nomor generasi; perubahan produk menaikkannya setelah commit, jadi
 * semua isi lama langsung tidak terpakai dan habis sendiri. Pembaca yang masih memegang data sebelum commit hanya
 * bisa menulis ke generasi lama.
 * <p>
 * Tanpa Redis, katalog dibaca langsung dari database.
 */
@Component
@RequiredArgsConstructor
@Slf4j
class CatalogCache {

    static final String GENERATION = "finledger:catalog:generation";
    private static final String PREFIX = "finledger:catalog:";
    private static final Duration TTL = Duration.ofMinutes(10);

    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;

    <T> T get(String key, Class<T> type, Supplier<T> loader) {
        String fullKey;
        try {
            String generation = redis.opsForValue().get(GENERATION);
            fullKey = PREFIX + (generation == null ? "0" : generation) + ":" + key;
            String cached = redis.opsForValue().get(fullKey);
            if (cached != null) {
                return objectMapper.readValue(cached, type);
            }
        } catch (RuntimeException ex) {
            log.warn("Cache katalog tidak bisa dibaca: {}", ex.getMessage());
            return loader.get();
        }
        T loaded = loader.get();
        if (loaded == null) {
            // SKU karangan tidak ikut memenuhi Redis.
            return null;
        }
        try {
            redis.opsForValue().set(fullKey, objectMapper.writeValueAsString(loaded), TTL);
        } catch (RuntimeException ex) {
            log.warn("Cache katalog tidak bisa ditulis: {}", ex.getMessage());
        }
        return loaded;
    }

    void invalidateAfterCommit() {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    redis.opsForValue().increment(GENERATION);
                } catch (RuntimeException ex) {
                    log.warn("Cache katalog gagal dikosongkan, isi lama bertahan paling lama {}: {}", TTL, ex.getMessage());
                }
            }
        });
    }
}
