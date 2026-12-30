package com.kiosq.zledger.controller;

import com.kiosq.zledger.infrastructure.metrics.SystemMetricsReader;
import com.kiosq.zledger.dto.SystemMetricsResponse;
import com.kiosq.zledger.dto.VoucherRaceResponse;
import com.kiosq.zledger.service.VoucherRaceService;
import com.kiosq.zledger.dto.IdempotencyInspectionResponse;
import com.kiosq.zledger.dto.OutboxEventResponse;
import com.kiosq.zledger.dto.OutboxSummaryResponse;
import com.kiosq.zledger.dto.PageResponse;
import com.kiosq.zledger.dto.DeadLetterResponse;
import com.kiosq.zledger.infrastructure.kafka.DeadLetterService;
import com.kiosq.zledger.service.AdminInspectionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Endpoint inspeksi untuk kebutuhan demo dan audit.
 * <p>
 * Semuanya read-only kecuali kirim ulang dead letter dan uji konkurensi. Semua endpoint di bawah {@code /api/v1/admin/**}
 * dibatasi untuk role ADMIN oleh {@code SecurityConfig}.
 */
@RestController
@RequestMapping("/api/v1/admin")
@RequiredArgsConstructor
@Tag(name = "Admin", description = "Inspeksi read-only: outbox Kafka dan cache idempotency")
public class AdminController {

    private final AdminInspectionService adminInspectionService;
    private final DeadLetterService deadLetterService;
    private final SystemMetricsReader systemMetricsReader;
    private final VoucherRaceService voucherRaceService;
    @GetMapping("/outbox")
    @Operation(
            summary = "Daftar event outbox",
            description = "Read-only. Menunjukkan event yang diantrekan untuk Kafka beserta status publikasinya."
    )
    public ResponseEntity<PageResponse<OutboxEventResponse>> listOutbox(
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {

        return ResponseEntity.ok(adminInspectionService.listOutbox(status, page, size));
    }

    @GetMapping("/outbox/summary")
    @Operation(summary = "Ringkasan outbox", description = "Jumlah event outbox per status.")
    public ResponseEntity<OutboxSummaryResponse> outboxSummary() {
        return ResponseEntity.ok(adminInspectionService.outboxSummary());
    }

    @GetMapping("/metrics")
    @Operation(summary = "Ringkasan metrik aplikasi",
            description = "Checkout, HTTP, koneksi database, memori, dan Kafka sejak aplikasi terakhir dinyalakan.")
    public ResponseEntity<SystemMetricsResponse> metrics() {
        return ResponseEntity.ok(systemMetricsReader.read());
    }

    @PostMapping("/proofs/voucher-race")
    @Operation(summary = "Uji konkurensi voucher",
            description = "Dua puluh dompet uji menukar voucher baru berkuota lima secara bersamaan. "
                    + "409 bila uji lain sedang berjalan.")
    public ResponseEntity<VoucherRaceResponse> voucherRace() {
        return ResponseEntity.ok(voucherRaceService.run());
    }

    @GetMapping("/dead-letters")
    @Operation(summary = "Pesan Kafka yang gagal diproses",
            description = "Jumlah pesan yang menunggu di topik .dlt. 503 bila Kafka tidak tersedia.")
    public ResponseEntity<List<DeadLetterResponse>> deadLetters() {
        return ResponseEntity.ok(deadLetterService.list());
    }

    @PostMapping("/dead-letters/replay")
    @Operation(summary = "Kirim ulang pesan yang gagal",
            description = "Mengirim semua pesan .dlt kembali ke topik asalnya. Aman diulang: consumer mengabaikan "
                    + "pesan yang sudah diproses. Pesan yang gagal lagi kembali ke .dlt.")
    public ResponseEntity<DeadLetterResponse> replayDeadLetters(@RequestParam String topic) {
        return ResponseEntity.ok(deadLetterService.replay(topic));
    }

    @GetMapping("/idempotency")
    @Operation(
            summary = "Inspeksi cache idempotency",
            description = "Read-only. Menampilkan respons yang tersimpan di Redis untuk satu kunci idempotency."
    )
    public ResponseEntity<IdempotencyInspectionResponse> inspectIdempotency(
            @RequestParam String key) {

        return ResponseEntity.ok(adminInspectionService.inspectIdempotency(key));
    }
}
