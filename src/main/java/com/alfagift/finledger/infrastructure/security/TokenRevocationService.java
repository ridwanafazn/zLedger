package com.alfagift.finledger.infrastructure.security;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;

/**
 * Daftar pencabutan access token berbasis Redis.
 * <p>
 * JWT bersifat stateless, sehingga token yang sudah diterbitkan tetap valid
 * sampai kedaluwarsa. Setiap username bisa punya satu penanda dengan TTL sama
 * dengan umur token:
 * <ul>
 *   <li>{@link #revoke}: semua token ditolak (akun dinonaktifkan atau password di-reset admin)</li>
 *   <li>{@link #revokeIssuedBefore}: hanya token lama yang ditolak, sehingga login baru langsung
 *       berlaku (akun diaktifkan lagi atau password diganti)</li>
 * </ul>
 * <p>
 * Redis dipilih agar pengecekan tetap O(1) dan tidak membebani database.
 */
@Service
@Slf4j
public class TokenRevocationService {

    private static final String PREFIX = "finledger:auth:revoked:";

    private static final String ALL = "all";

    private final StringRedisTemplate redisTemplate;
    private final long ttlSeconds;

    public TokenRevocationService(StringRedisTemplate redisTemplate,
                                  @Value("${app.security.jwt.expiry-minutes:60}") long expiryMinutes) {
        this.redisTemplate = redisTemplate;
        this.ttlSeconds = expiryMinutes * 60;
    }

    public void revoke(String username) {
        mark(username, ALL);
    }

    public void revokeIssuedBefore(String username, Instant cutoff) {
        mark(username, String.valueOf(cutoff.toEpochMilli()));
    }

    private void mark(String username, String value) {
        redisTemplate.opsForValue().set(PREFIX + username, value, Duration.ofSeconds(ttlSeconds));
    }

    /**
     * Gagal-terbuka (fail-open) bila Redis bermasalah: API tetap melayani request,
     * dan kejadiannya dicatat agar bisa ditindaklanjuti.
     */
    public boolean isRevoked(String username, long issuedAtMillis) {
        try {
            String mark = redisTemplate.opsForValue().get(PREFIX + username);
            // "1" ditulis versi sebelumnya dan berarti semua token.
            return mark != null && (ALL.equals(mark) || "1".equals(mark)
                    || issuedAtMillis < Long.parseLong(mark));
        } catch (RuntimeException ex) {
            log.warn("Gagal memeriksa status pencabutan token untuk '{}': {}", username, ex.getMessage());
            return false;
        }
    }
}
