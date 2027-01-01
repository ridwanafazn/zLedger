package com.kiosq.zledger;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

import java.util.TimeZone;

/**
 * Entry point untuk FinLedger Engine.
 * <p>
 * Modular Monolith dengan Clean Architecture.
 * Paket yang dipindai secara automatik oleh Spring Boot:
 * {@code com.kiosq.zledger} dan semua sub-paket.
 */
@SpringBootApplication
public class FinLedgerEngineApplication {

    static {
        // Waktu disimpan sebagai LocalDateTime tanpa zona, dan klien membacanya sebagai UTC.
        // Tanpa ini, hasilnya bergantung pada zona waktu mesin yang menjalankan aplikasi.
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
    }

    public static void main(String[] args) {
        SpringApplication.run(FinLedgerEngineApplication.class, args);
    }
}