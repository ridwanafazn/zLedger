package com.kiosq.zledger.remote;

import com.kiosq.zledger.domain.enums.LocationType;
import com.kiosq.zledger.dto.LocationResponse;
import com.kiosq.zledger.infrastructure.ServiceUnavailableException;
import com.kiosq.zledger.service.LocationPort;
import lombok.RequiredArgsConstructor;

import java.time.Duration;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Lokasi hampir tidak pernah berubah tetapi dibaca di setiap halaman. Disimpan 30 detik, dan isi lama tetap dipakai
 * selama service ledger mati.
 */
@RequiredArgsConstructor
class CachedLocations implements LocationPort {

    private static final long TTL_NANOS = Duration.ofSeconds(30).toNanos();
    private static final int MAX_ENTRIES = 5_000;

    private record Entry(Object value, long loadedAt) {
        boolean fresh() {
            return System.nanoTime() - loadedAt < TTL_NANOS;
        }
    }

    private final LocationPort remote;
    private final Map<Object, Entry> entries = new ConcurrentHashMap<>();

    @Override
    public List<LocationResponse> active(LocationType type, String q) {
        return q == null ? cached(List.of("active", type), () -> remote.active(type, null)) : remote.active(type, q);
    }

    @Override
    public LocationResponse get(UUID id, boolean includeInactive) {
        return cached(List.of(id, includeInactive), () -> remote.get(id, includeInactive));
    }

    @Override
    public Map<UUID, LocationResponse> byId(Collection<UUID> ids) {
        List<UUID> stale = ids.stream().distinct().filter(id -> {
            Entry entry = entries.get(List.of(id, true));
            return entry == null || !entry.fresh();
        }).toList();
        Map<UUID, LocationResponse> loaded = new HashMap<>();
        if (!stale.isEmpty()) {
            try {
                loaded.putAll(remote.byId(stale));
                loaded.forEach((id, location) -> put(List.of(id, true), location));
            } catch (ServiceUnavailableException ex) {
                if (stale.stream().anyMatch(id -> !entries.containsKey(List.of(id, true)))) {
                    throw ex;
                }
            }
        }
        for (UUID id : ids) {
            Entry entry = entries.get(List.of(id, true));
            if (entry != null) {
                loaded.putIfAbsent(id, (LocationResponse) entry.value());
            }
        }
        return loaded;
    }

    /** Hak akses tidak memakai isi lama; {@code LocationAccess} sudah menyimpannya 60 detik di Redis. */
    @Override
    public Set<String> grants(String username) {
        return remote.grants(username);
    }

    @SuppressWarnings("unchecked")
    private <T> T cached(Object key, Supplier<T> load) {
        Entry entry = entries.get(key);
        if (entry != null && entry.fresh()) {
            return (T) entry.value();
        }
        try {
            T value = load.get();
            put(key, value);
            return value;
        } catch (ServiceUnavailableException ex) {
            if (entry == null) {
                throw ex;
            }
            return (T) entry.value();
        }
    }

    private void put(Object key, Object value) {
        if (entries.size() >= MAX_ENTRIES) {
            entries.clear();
        }
        entries.put(key, new Entry(value, System.nanoTime()));
    }
}
