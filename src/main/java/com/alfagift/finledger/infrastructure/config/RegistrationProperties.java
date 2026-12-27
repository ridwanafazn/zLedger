package com.alfagift.finledger.infrastructure.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.math.BigDecimal;

/**
 * Saldo awal dompet yang dibuat saat registrasi publik.
 * <p>
 * Aplikasi ini belum punya fitur isi saldo, jadi tanpa saldo awal akun baru
 * tidak bisa belanja. Isi 0 untuk mematikannya.
 *
 * @param welcomeIdr    saldo awal dompet IDR
 * @param welcomePoints saldo awal dompet A_POIN
 */
@ConfigurationProperties(prefix = "app.registration")
public record RegistrationProperties(
        @DefaultValue("0") BigDecimal welcomeIdr,
        @DefaultValue("0") BigDecimal welcomePoints) {

    public RegistrationProperties {
        if (welcomeIdr.signum() < 0 || welcomePoints.signum() < 0) {
            throw new IllegalArgumentException("Saldo awal registrasi tidak boleh negatif");
        }
    }
}
