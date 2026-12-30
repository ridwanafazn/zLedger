package com.kiosq.zledger.infrastructure.security;

import com.kiosq.zledger.domain.enums.UserRole;
import com.kiosq.zledger.repository.UserRoleLocationRepository;
import jakarta.persistence.EntityNotFoundException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Batas akses data per lokasi. ADMIN boleh ke semua lokasi; role lain hanya ke lokasi yang
 * ditugaskan untuk role itu.
 * <p>
 * Penugasan dibaca per request (bukan dari JWT) dengan cache Redis 60 detik yang dihapus saat
 * penugasan berubah. Tanpa Redis, langsung dibaca dari database.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class LocationAccess {

    private static final String PREFIX = "finledger:auth:locations:";
    private static final Duration TTL = Duration.ofSeconds(60);

    private final UserRoleLocationRepository repository;
    private final StringRedisTemplate redisTemplate;

    public boolean canAccess(Authentication authentication, UUID locationId, UserRole... allowed) {
        if (WalletAccess.isAdmin(authentication)) {
            return true;
        }
        if (authentication == null) {
            return false;
        }
        Set<String> held = authentication.getAuthorities().stream()
                .map(Object::toString).collect(Collectors.toSet());
        Set<String> grants = null;
        for (UserRole role : allowed) {
            // Token harus masih memuat role-nya; penugasan saja tidak cukup.
            if (!held.contains("ROLE_" + role)) {
                continue;
            }
            grants = grants == null ? grants(authentication.getName()) : grants;
            if (grants.contains(role + ":" + locationId)) {
                return true;
            }
        }
        return false;
    }

    /** Lokasi lain dijawab 404, sama dengan lokasi yang tidak ada, supaya keberadaannya tidak bocor. */
    public void require(Authentication authentication, UUID locationId, UserRole... allowed) {
        if (!canAccess(authentication, locationId, allowed)) {
            throw new EntityNotFoundException("Lokasi tidak ditemukan: " + locationId);
        }
    }

    /** Pengadaan pusat bekerja di semua lokasi, jadi tidak punya penugasan. */
    public void requireOrProcurement(Authentication authentication, UUID locationId, UserRole... allowed) {
        if (!WalletAccess.isProcurement(authentication)) {
            require(authentication, locationId, allowed);
        }
    }

    public void evict(String username) {
        redisTemplate.delete(PREFIX + username);
    }

    private Set<String> grants(String username) {
        String key = PREFIX + username;
        try {
            String cached = redisTemplate.opsForValue().get(key);
            if (cached != null) {
                return Set.of(cached.split(","));
            }
        } catch (RuntimeException ex) {
            log.warn("Cache lokasi tidak bisa dibaca: {}", ex.getMessage());
            return load(username);
        }
        Set<String> grants = load(username);
        redisTemplate.opsForValue().set(key, String.join(",", grants), TTL);
        return grants;
    }

    private Set<String> load(String username) {
        return repository.findByUsername(username).stream()
                .map(grant -> grant.getRole() + ":" + grant.getLocationId())
                .collect(Collectors.toSet());
    }
}
