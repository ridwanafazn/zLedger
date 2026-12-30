package com.kiosq.gateway;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.Map;

/**
 * Meneruskan permintaan ke service pemiliknya; rutenya ada di application.yml. Token diperiksa di setiap service, bukan
 * di sini, supaya service tetap aman bila didatangi langsung.
 */
@SpringBootApplication
public class GatewayApplication {

    public static void main(String[] args) {
        SpringApplication.run(GatewayApplication.class, args);
    }

    /** Jawaban saat sebuah service mati atau terlalu lambat, dengan bentuk yang sama seperti kesalahan lain. */
    @RestController
    static class Unavailable {

        @RequestMapping("/unavailable/{service}")
        ResponseEntity<Map<String, Object>> unavailable(@PathVariable String service) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                    .header("Retry-After", "10")
                    .body(Map.of("type", "https://api.finledger.com/errors/service-unavailable",
                            "title", "Service Unavailable", "status", 503, "errorCode", "SERVICE_UNAVAILABLE",
                            "detail", "Layanan " + service + " sedang tidak tersedia. Coba lagi sebentar lagi",
                            "timestamp", Instant.now().toString()));
        }
    }
}
