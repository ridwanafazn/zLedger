package com.kiosq.zledger.dto;

import java.time.Instant;

/**
 * Ringkasan metrik aplikasi sejak proses terakhir dinyalakan.
 */
public record SystemMetricsResponse(Checkout checkout, Http http, Database db, Jvm jvm, Kafka kafka,
                                    Reconciliation reconciliation, Instant fetchedAt) {

    public record Checkout(long count, double totalSeconds, double maxSeconds, double avgMs) {
    }

    /** @param errorRate persen respons 5xx */
    public record Http(long count, long errorCount, double errorRate) {
    }

    public record Database(int active, int idle, int max, int pending) {
    }

    public record Jvm(double heapUsedMb, double heapMaxMb) {
    }

    /** @param listenerCount jumlah pesan yang diproses consumer */
    public record Kafka(long listenerCount, long deadLettered) {
    }

    public record Reconciliation(int discrepanciesLast) {
    }
}
