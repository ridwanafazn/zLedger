package com.kiosq.zledger.infrastructure.security;

import com.kiosq.zledger.infrastructure.TooManyAttemptsException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * Membatasi tebakan password: 10 kegagalan per 5 menit untuk satu username dari satu alamat IP.
 * <p>
 * IP ikut dihitung supaya orang lain tidak bisa mengunci akun seseorang dari tempat berbeda.
 * Bila Redis mati, login tetap jalan tanpa batas ini.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class LoginAttemptService {

    static final int MAX_FAILURES = 10;
    static final Duration WINDOW = Duration.ofMinutes(5);
    private static final String PREFIX = "finledger:auth:failures:";

    private final StringRedisTemplate redisTemplate;

    public void requireAllowed(String username, String address) {
        String key = key(username, address);
        try {
            String failures = redisTemplate.opsForValue().get(key);
            if (failures == null || Integer.parseInt(failures) < MAX_FAILURES) {
                return;
            }
            Long wait = redisTemplate.getExpire(key, TimeUnit.SECONDS);
            throw new TooManyAttemptsException(wait == null || wait < 1 ? 1 : wait);
        } catch (TooManyAttemptsException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            log.warn("Batas percobaan login tidak bisa diperiksa: {}", ex.getMessage());
        }
    }

    public void failed(String username, String address) {
        String key = key(username, address);
        try {
            // Jendela dihitung dari kegagalan pertama dan tidak diperpanjang kegagalan berikutnya.
            redisTemplate.opsForValue().setIfAbsent(key, "0", WINDOW);
            Long failures = redisTemplate.opsForValue().increment(key);
            if (failures != null && failures == 1) {
                redisTemplate.expire(key, WINDOW);
            }
        } catch (RuntimeException ex) {
            log.warn("Kegagalan login tidak tercatat: {}", ex.getMessage());
        }
    }

    public void succeeded(String username, String address) {
        try {
            redisTemplate.delete(key(username, address));
        } catch (RuntimeException ex) {
            log.warn("Hitungan kegagalan login tidak terhapus: {}", ex.getMessage());
        }
    }

    private static String key(String username, String address) {
        return PREFIX + username.trim().toLowerCase(Locale.ROOT) + ":" + address;
    }
}
