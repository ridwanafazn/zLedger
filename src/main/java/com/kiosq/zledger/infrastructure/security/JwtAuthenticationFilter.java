package com.kiosq.zledger.infrastructure.security;

import java.util.ArrayList;
import io.jsonwebtoken.Claims;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;

/**
 * Membaca header {@code Authorization: Bearer <token>}, memvalidasi JWT, lalu
 * mengisi {@link SecurityContextHolder} dengan authority dari claim {@code roles}.
 * <p>
 * Token tidak valid tidak menggagalkan filter; request dibiarkan tanpa autentikasi
 * sehingga entry point mengembalikan 401 problem+json.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private static final String BEARER_PREFIX = "Bearer ";

    private final JwtService jwtService;
    private final TokenRevocationService tokenRevocationService;

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String header = request.getHeader("Authorization");

        if (header != null && header.startsWith(BEARER_PREFIX)
                && SecurityContextHolder.getContext().getAuthentication() == null) {
            String token = header.substring(BEARER_PREFIX.length()).trim();
            try {
                Claims claims = jwtService.parse(token);
                if (tokenRevocationService.isRevoked(claims.getSubject(), jwtService.issuedAtMillis(claims))) {
                    throw new IllegalStateException("Token telah dicabut");
                }
                List<SimpleGrantedAuthority> authorities = new ArrayList<>();
                jwtService.extractRoles(claims)
                        .forEach(role -> authorities.add(new SimpleGrantedAuthority("ROLE_" + role)));
                if (jwtService.isReadOnly(claims)) {
                    authorities.add(new SimpleGrantedAuthority(ReadOnlyAccountFilter.AUTHORITY));
                }

                var authentication = new UsernamePasswordAuthenticationToken(
                        claims.getSubject(), null, authorities);
                authentication.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
                SecurityContextHolder.getContext().setAuthentication(authentication);
            } catch (Exception ex) {
                log.debug("JWT tidak valid: {}", ex.getMessage());
                SecurityContextHolder.clearContext();
            }
        }

        filterChain.doFilter(request, response);
    }
}
