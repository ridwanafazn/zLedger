package com.kiosq.zledger.infrastructure.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;

/**
 * Pembuat dan validator JWT (HS256).
 * <p>
 * Secret diambil dari environment ({@code JWT_SECRET}) dan harus minimal 32 byte.
 * Token membawa {@code sub} (username) dan claim {@code roles}.
 */
@Service
public class JwtService {

    static final String SERVICE_ROLE = "SERVICE";
    private static final String READ_ONLY = "read_only";
    /** Waktu terbit dalam milidetik; {@code iat} standar hanya sampai detik. */
    private static final String ISSUED_AT_MS = "iat_ms";

    private final SecretKey signingKey;
    private final long expiryMinutes;

    public JwtService(@Value("${app.security.jwt.secret}") String secret,
                      @Value("${app.security.jwt.expiry-minutes:60}") long expiryMinutes) {
        this.signingKey = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
        this.expiryMinutes = expiryMinutes;
    }

    public String generateToken(String username, List<String> roles) {
        return generateToken(username, roles, false);
    }

    /** @param readOnly token hanya boleh dipakai membaca */
    public String generateToken(String username, List<String> roles, boolean readOnly) {
        Instant now = Instant.now();
        return Jwts.builder()
                .subject(username)
                .claim("roles", roles)
                .claim(READ_ONLY, readOnly)
                .claim(ISSUED_AT_MS, now.toEpochMilli())
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plusSeconds(expirySeconds())))
                .signWith(signingKey)
                .compact();
    }

    /** Token satu menit untuk memanggil {@code /internal} service lain. Role-nya tidak bisa dimiliki pengguna. */
    public String generateServiceToken(String service) {
        Instant now = Instant.now();
        return Jwts.builder().subject("service:" + service).claim("roles", List.of(SERVICE_ROLE))
                .claim(ISSUED_AT_MS, now.toEpochMilli())
                .issuedAt(Date.from(now)).expiration(Date.from(now.plusSeconds(60)))
                .signWith(signingKey).compact();
    }

    /**
     * @return claims bila token valid; melempar {@code JwtException} bila tidak.
     */
    public Claims parse(String token) {
        return Jwts.parser()
                .verifyWith(signingKey)
                .build()
                .parseSignedClaims(token)
                .getPayload();
    }

    @SuppressWarnings("unchecked")
    public List<String> extractRoles(Claims claims) {
        Object roles = claims.get("roles");
        return roles instanceof List<?> list ? (List<String>) list : List.of();
    }

    public long issuedAtMillis(Claims claims) {
        return claims.get(ISSUED_AT_MS) instanceof Number millis
                ? millis.longValue()
                : claims.getIssuedAt().getTime();
    }

    public boolean isReadOnly(Claims claims) {
        return Boolean.TRUE.equals(claims.get(READ_ONLY));
    }

    public boolean isValid(String token) {
        try {
            parse(token);
            return true;
        } catch (Exception ex) {
            return false;
        }
    }

    public long expirySeconds() {
        return expiryMinutes * 60;
    }
}
