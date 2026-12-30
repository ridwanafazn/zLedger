package com.kiosq.zledger.infrastructure.metrics;

import com.kiosq.zledger.dto.SystemMetricsResponse;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Collection;
import java.util.concurrent.TimeUnit;

/**
 * Membaca metrik untuk tab Sistem di Pusat bukti, supaya {@code /actuator/prometheus} tidak
 * perlu dibuka ke internet.
 */
@Component
@RequiredArgsConstructor
public class SystemMetricsReader {

    private static final double MEGABYTE = 1024 * 1024;

    private final MeterRegistry registry;

    public SystemMetricsResponse read() {
        Collection<Timer> checkouts = registry.find("ledger.checkout").timers();
        long checkoutCount = count(checkouts);
        double checkoutSeconds = checkouts.stream().mapToDouble(t -> t.totalTime(TimeUnit.SECONDS)).sum();
        double checkoutMax = checkouts.stream().mapToDouble(t -> t.max(TimeUnit.SECONDS)).max().orElse(0);

        Collection<Timer> requests = registry.find("http.server.requests").timers();
        long requestCount = count(requests);
        long errors = count(requests.stream()
                .filter(t -> t.getId().getTag("status") != null && t.getId().getTag("status").startsWith("5"))
                .toList());

        return new SystemMetricsResponse(
                new SystemMetricsResponse.Checkout(checkoutCount, checkoutSeconds, checkoutMax,
                        checkoutCount == 0 ? 0 : checkoutSeconds / checkoutCount * 1000),
                new SystemMetricsResponse.Http(requestCount, errors,
                        requestCount == 0 ? 0 : errors * 100.0 / requestCount),
                new SystemMetricsResponse.Database(
                        (int) gauge("hikaricp.connections.active"), (int) gauge("hikaricp.connections.idle"),
                        (int) gauge("hikaricp.connections.max"), (int) gauge("hikaricp.connections.pending")),
                new SystemMetricsResponse.Jvm(
                        gauge("jvm.memory.used", "area", "heap") / MEGABYTE,
                        gauge("jvm.memory.max", "area", "heap") / MEGABYTE),
                new SystemMetricsResponse.Kafka(count(registry.find("spring.kafka.listener").timers()),
                        (long) registry.find("finledger.kafka.dead_lettered").counters().stream()
                                .mapToDouble(Counter::count).sum()),
                new SystemMetricsResponse.Reconciliation(
                        (int) gauge("finledger.reconciliation.discrepancies.last")),
                Instant.now());
    }

    private static long count(Collection<Timer> timers) {
        return timers.stream().mapToLong(Timer::count).sum();
    }

    private double gauge(String name, String... tags) {
        // Sebagian pool memori melaporkan -1 (tanpa batas) atau NaN.
        return registry.find(name).tags(tags).gauges().stream()
                .mapToDouble(Gauge::value).filter(value -> value > 0).sum();
    }
}
