package com.alfagift.finledger.infrastructure.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Contact;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.info.License;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springdoc.core.customizers.OperationCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Metadata OpenAPI agar dokumentasi tidak tampil sebagai "OpenAPI definition v0".
 */
@Configuration
public class OpenApiConfig {

    @Bean
    public OpenAPI finLedgerOpenAPI() {
        return new OpenAPI().info(new Info()
                .title("FinLedger Engine API")
                .version("1.0.0")
                .description("""
                        High-concurrency double-entry ledger untuk multi-tender checkout,
                        flash sale redemption, dan audit trail immutable.

                        **Mencoba endpoint yang butuh login**

                        1. Jalankan `POST /api/v1/auth/login`, lalu salin `accessToken` dari jawabannya.
                        2. Klik **Authorize**, tempel token itu (tanpa kata `Bearer`), lalu klik **Authorize** lagi.
                        3. Bila ada kolom `X-Idempotency-Key`, isi teks unik untuk setiap aksi baru.

                        Token berlaku 60 menit. Endpoint admin membutuhkan akun dengan role ADMIN.

                        Semua error mengikuti RFC 7807 (`application/problem+json`).
                        Setiap response menyertakan `X-Request-ID` untuk penelusuran log.
                        """)
                .contact(new Contact()
                        .name("Ridwan")
                        .url("https://github.com/ridwan"))
                .license(new License()
                        .name("Portfolio Project")
                        .url("https://github.com/ridwan")))
                .components(new Components().addSecuritySchemes("bearerAuth",
                        new SecurityScheme()
                                .type(SecurityScheme.Type.HTTP)
                                .scheme("bearer")
                                .description("Tempel accessToken dari POST /api/v1/auth/login, tanpa kata Bearer.")
                                .bearerFormat("JWT")))
                .addSecurityItem(new SecurityRequirement().addList("bearerAuth"));
    }

    /** Satu penjelasan untuk kolom kunci idempotency di semua endpoint yang memakainya. */
    @Bean
    public OperationCustomizer idempotencyKeyDescription() {
        return (operation, handler) -> {
            if (operation.getParameters() != null) {
                operation.getParameters().stream()
                        .filter(parameter -> "X-Idempotency-Key".equals(parameter.getName()))
                        .forEach(parameter -> parameter.description("Teks unik per aksi, misalnya UUID. " +
                                "Mengirim ulang kunci yang sama tidak memproses aksi itu dua kali."));
            }
            return operation;
        };
    }
}
