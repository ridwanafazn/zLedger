package com.kiosq.zledger.infrastructure.security;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

/**
 * Konfigurasi keamanan stateless berbasis JWT + RBAC.
 * <p>
 * Matriks otorisasi:
 * <ul>
 *   <li>Publik: login, register, refresh, logout, ganti password (memeriksa password lama), Swagger/OpenAPI, health/info,
 *       dan {@code /actuator/prometheus} (hanya ada di port manajemen, yang tidak diteruskan reverse proxy)</li>
 *   <li>{@code /internal/**}: hanya token service (ADR-013)</li>
 *   <li>{@code /api/v1/users/**}: ADMIN</li>
 *   <li>{@code /api/v1/settlements/**} dan {@code /api/v1/reconciliation/**}: ADMIN</li>
 *   <li>{@code POST /payment-proofs}: CUSTOMER/MERCHANT/ADMIN; {@code DELETE /payment-proofs/*}: ADMIN</li>
 *   <li>{@code PATCH /accounts/*&#47;status} dan {@code POST /accounts}: ADMIN</li>
 *   <li>{@code POST /checkout} dan {@code POST /redeem}: CUSTOMER/MERCHANT/ADMIN</li>
 *   <li>Mengubah {@code /products}, {@code /locations}, dan stok awal: PROCUREMENT/ADMIN; membacanya: semua yang masuk</li>
 *   <li>Membaca {@code /stock/**}: petugas dan pemilik waralaba (dibatasi lokasi), PROCUREMENT, ADMIN</li>
 *   <li>{@code /orders/**}: CUSTOMER, dan ADMIN untuk membaca; {@code /store-orders/**}: STORE_STAFF (dibatasi
 *       lokasi) dan ADMIN; {@code /refunds/**}: ADMIN</li>
 *   <li>Endpoint lain: wajib terautentikasi</li>
 * </ul>
 */
@Configuration
@EnableConfigurationProperties(SecurityUsersProperties.class)
public class SecurityConfig {

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http,
                                                   JwtAuthenticationFilter jwtAuthenticationFilter,
                                                   SecurityProblemResponseWriter problemWriter) throws Exception {
        http
                .cors(Customizer.withDefaults())
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/api/v1/auth/login", "/api/v1/auth/register",
                                "/api/v1/auth/refresh", "/api/v1/auth/logout",
                                "/api/v1/auth/change-password",
                                "/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html",
                                "/actuator/health", "/actuator/info", "/actuator/prometheus").permitAll()
                        .requestMatchers("/internal/**").hasRole(JwtService.SERVICE_ROLE)
                        .requestMatchers("/api/v1/users/**").hasRole("ADMIN")
                        .requestMatchers("/api/v1/admin/**").hasRole("ADMIN")
                        .requestMatchers("/api/v1/settlements", "/api/v1/settlements/**",
                                "/api/v1/reconciliation", "/api/v1/reconciliation/**").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.GET, "/api/v1/products", "/api/v1/products/**",
                                "/api/v1/locations", "/api/v1/locations/**").authenticated()
                        .requestMatchers("/api/v1/products", "/api/v1/products/**",
                                "/api/v1/locations", "/api/v1/locations/**").hasAnyRole("PROCUREMENT", "ADMIN")
                        .requestMatchers("/api/v1/stock/reconciliation").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.POST, "/api/v1/stock/quarantine/removed")
                        .hasAnyRole("STORE_STAFF", "DC_STAFF", "ADMIN")
                        .requestMatchers(HttpMethod.GET, "/api/v1/stock", "/api/v1/stock/**")
                        .hasAnyRole("STORE_STAFF", "DC_STAFF", "FRANCHISE_OWNER", "PROCUREMENT", "ADMIN")
                        .requestMatchers("/api/v1/stock", "/api/v1/stock/**").hasAnyRole("PROCUREMENT", "ADMIN")
                        .requestMatchers("/api/v1/suppliers", "/api/v1/suppliers/**", "/api/v1/replenishment/**",
                                "/api/v1/lots", "/api/v1/lots/**", "/api/v1/recalls",
                                "/api/v1/stock-counts/*/approve", "/api/v1/stock-counts/*/reject",
                                "/api/v1/assets/retirements").hasAnyRole("PROCUREMENT", "ADMIN")
                        .requestMatchers("/api/v1/purchase-orders/*/receipts",
                                "/api/v1/stock-transfers/*/dispatch").hasAnyRole("DC_STAFF", "ADMIN")
                        .requestMatchers("/api/v1/stock-transfers/*/receive", "/api/v1/assets/swaps",
                                "/api/v1/assets/returns").hasAnyRole("STORE_STAFF", "ADMIN")
                        .requestMatchers("/api/v1/assets/refills", "/api/v1/assets/moves")
                        .hasAnyRole("STORE_STAFF", "DC_STAFF", "ADMIN")
                        .requestMatchers("/api/v1/assets", "/api/v1/assets/**")
                        .hasAnyRole("STORE_STAFF", "DC_STAFF", "PROCUREMENT", "ADMIN")
                        .requestMatchers(HttpMethod.GET, "/api/v1/purchase-orders", "/api/v1/purchase-orders/**")
                        .hasAnyRole("DC_STAFF", "PROCUREMENT", "ADMIN")
                        .requestMatchers(HttpMethod.GET, "/api/v1/stock-transfers", "/api/v1/stock-transfers/**",
                                "/api/v1/stock-counts", "/api/v1/stock-counts/**")
                        .hasAnyRole("STORE_STAFF", "DC_STAFF", "PROCUREMENT", "ADMIN")
                        .requestMatchers("/api/v1/purchase-orders", "/api/v1/purchase-orders/**",
                                "/api/v1/stock-transfers", "/api/v1/stock-transfers/**")
                        .hasAnyRole("PROCUREMENT", "ADMIN")
                        .requestMatchers("/api/v1/stock-counts", "/api/v1/stock-counts/**")
                        .hasAnyRole("STORE_STAFF", "DC_STAFF", "ADMIN")
                        .requestMatchers("/api/v1/franchise/agreements").hasRole("ADMIN")
                        .requestMatchers("/api/v1/franchise/**").hasAnyRole("FRANCHISE_OWNER", "ADMIN")
                        .requestMatchers(HttpMethod.GET, "/api/v1/orders", "/api/v1/orders/**")
                        .hasAnyRole("CUSTOMER", "ADMIN")
                        // Dibayar dari dompet pemilik token; akun admin tidak punya dompet.
                        .requestMatchers("/api/v1/orders", "/api/v1/orders/**").hasRole("CUSTOMER")
                        .requestMatchers("/api/v1/store-orders", "/api/v1/store-orders/**")
                        .hasAnyRole("STORE_STAFF", "ADMIN")
                        .requestMatchers("/api/v1/refunds", "/api/v1/refunds/**").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.POST, "/api/v1/ledger/accounts").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.PATCH, "/api/v1/ledger/accounts/*/status").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.POST, "/api/v1/ledger/transactions/*/reverse").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.POST, "/api/v1/vouchers").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.PATCH, "/api/v1/vouchers/*/status").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.POST, "/api/v1/vouchers/*/redeem")
                        .hasAnyRole("CUSTOMER", "MERCHANT", "ADMIN")
                        .requestMatchers(HttpMethod.POST, "/api/v1/payment-proofs",
                                "/api/v1/payment-proofs/presign")
                        .hasAnyRole("CUSTOMER", "MERCHANT", "ADMIN")
                        .requestMatchers(HttpMethod.POST, "/api/v1/payment-proofs/*/complete")
                        .hasAnyRole("CUSTOMER", "MERCHANT", "ADMIN")
                        .requestMatchers("/api/v1/payment-proofs/retention/**").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.DELETE, "/api/v1/payment-proofs/*").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.POST, "/api/v1/ledger/checkout")
                        .hasAnyRole("CUSTOMER", "MERCHANT", "ADMIN")
                        // Tidak mengecek voucher/kuota; pelanggan memakai /vouchers/{id}/redeem
                        .requestMatchers(HttpMethod.POST, "/api/v1/ledger/redeem").hasRole("ADMIN")
                        .anyRequest().authenticated())
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint(problemWriter)
                        .accessDeniedHandler(problemWriter))
                .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class)
                .addFilterAfter(new ReadOnlyAccountFilter(problemWriter), JwtAuthenticationFilter.class);

        return http.build();
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public AuthenticationManager authenticationManager(AuthenticationConfiguration configuration) throws Exception {
        return configuration.getAuthenticationManager();
    }
}
