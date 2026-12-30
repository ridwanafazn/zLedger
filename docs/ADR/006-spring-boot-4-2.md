# ADR-006: Spring Boot 4.2 dan Spring Cloud 2026.0

- **Status:** Diterima (F1.2)
- **Tanggal:** 2026-12-30
- **Konteks:** Aplikasi memakai Spring Boot 3.4.0, yang dukungan open source-nya sudah berakhir. F5 membutuhkan Spring Cloud.

## Keputusan
Naik ke **Spring Boot 4.2.1** di F1.2, tetap di Java 21. Di F5 memakai **Spring Cloud 2026.0.1**.

## Alasan
- POM Spring Cloud 2026.0.1 dibangun di atas Boot 4.2.1. Kereta 2025.1.x menargetkan Boot 4.0 yang dukungannya habis 31 Desember 2026.
- springdoc 3.3.1 dan Redisson 4.9.0 dibangun terhadap Boot 4.2.0.
- Upgrade dilakukan sebelum fitur baru, supaya kode yang harus dimigrasi paling sedikit.

## Yang harus diperiksa di F1.2
- **Versi yang dipaku di `pom.xml`** (Flyway 10.17.1, Lombok 1.18.36, Testcontainers 1.21.3): ikuti versi dari Boot. Testcontainers 2 mengganti nama modul.
- **Starter Boot 4 dipecah per modul**, termasuk Flyway. Migrasi yang diam-diam tidak jalan harus tertangkap test.
- **Jackson 3** mengganti package. Yang tersentuh: `IdempotencyAspect`, `OutboxRelay`, `OutboxService`, `SecurityProblemResponseWriter`, `AdminInspectionServiceImpl`. Respons Redis dan payload outbox lama harus tetap terbaca.
- **Klien Kafka 4.4** terhadap broker 3.5 (cp-kafka 7.5.0): uji, atau naikkan broker.
- **Redisson** tidak dipakai langsung oleh kode; hapus bila koneksi Redis bawaan Boot mencukupi.

## Konsekuensi
- Upgrade dan perubahan nama package dikerjakan dalam dua commit terpisah.
- Versi patch diperiksa ulang saat F1.2 dan F5 dimulai.

## Yang ditemukan saat dikerjakan
- Jackson 3 menolak `null` untuk field primitif, sehingga `totalQuota` menjadi `Integer` dengan `@NotNull`.
- Hibernate 7 membaca zona waktu JVM sekali saja saat pertama dipakai. Aplikasi aman karena zona ditetapkan sebelum Spring
  menyala, tetapi integration test di mesin WIB mencatat waktu 7 jam lebih maju. Test kini berjalan dengan `-Duser.timezone=UTC`.

## Sumber
- [Spring Cloud 2026.0.1](https://spring.io/blog/2026/12/18/spring-cloud-2026-0-1-has-been-released/)
- POM di Maven Central: `spring-cloud-build` 5.1.1, `spring-boot-dependencies` 4.2.1
- [Akhir dukungan Spring Boot](https://www.osseva.io/eol/spring-boot)
