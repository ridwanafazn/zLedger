package com.kiosq.zledger.infrastructure.outbox;

import com.kiosq.zledger.domain.entities.OutboxEvent;
import com.kiosq.zledger.domain.enums.OutboxStatus;
import com.kiosq.zledger.domain.events.PointsAwardedEvent;
import com.kiosq.zledger.repository.OutboxEventRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Mengirim event {@code PENDING} dari outbox ke topik Kafka masing-masing.
 * <p>
 * Event satu kunci dikirim berurutan; event kunci lain dikirim bersamaan. Aman dijalankan
 * beberapa instance sekaligus karena baris yang sedang dikirim terkunci.
 * <p>
 * Setelah {@code max-attempts} kegagalan status menjadi {@code FAILED}, lalu dijadwalkan ulang
 * berkala. Pengiriman bersifat <b>at-least-once</b>; consumer harus idempoten.
 */
@Component
@Slf4j
public class OutboxRelay {

    /** Batas putaran per jadwal, supaya antrean panjang tidak menahan jadwal lain. */
    private static final int MAX_BATCHES = 20;

    private final OutboxEventRepository outboxEventRepository;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final TransactionTemplate transaction;
    private final int maxAttempts;

    public OutboxRelay(OutboxEventRepository outboxEventRepository,
                       KafkaTemplate<String, String> kafkaTemplate,
                       PlatformTransactionManager transactionManager,
                       @Value("${app.outbox.max-attempts:5}") int maxAttempts) {
        this.outboxEventRepository = outboxEventRepository;
        this.kafkaTemplate = kafkaTemplate;
        this.transaction = new TransactionTemplate(transactionManager);
        this.maxAttempts = maxAttempts;
    }

    @Scheduled(fixedDelayString = "${app.outbox.poll-interval-ms:2000}")
    public void publishPendingEvents() {
        for (int batch = 0; batch < MAX_BATCHES; batch++) {
            if (!Boolean.TRUE.equals(transaction.execute(status -> publishBatch()))) {
                return;
            }
        }
    }

    /** @return {@code true} bila semua terkirim dan mungkin masih ada event berikutnya */
    private boolean publishBatch() {
        List<OutboxEvent> events = outboxEventRepository.claimPending();
        Map<OutboxEvent, CompletableFuture<?>> sending = new LinkedHashMap<>();
        boolean healthy = true;
        for (OutboxEvent event : events) {
            try {
                sending.put(event, kafkaTemplate.send(topicOf(event), keyOf(event), event.getPayload()));
            } catch (RuntimeException ex) {
                // Kemungkinan besar broker mati: sisanya menunggu putaran berikutnya.
                fail(event, ex);
                healthy = false;
                break;
            }
        }
        for (Map.Entry<OutboxEvent, CompletableFuture<?>> entry : sending.entrySet()) {
            OutboxEvent event = entry.getKey();
            try {
                entry.getValue().get(15, TimeUnit.SECONDS);
                event.setStatus(OutboxStatus.PUBLISHED);
                event.setPublishedAt(LocalDateTime.now());
                event.setLastError(null);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                fail(event, ex);
                healthy = false;
            } catch (Exception ex) {
                fail(event, ex);
                healthy = false;
            }
        }
        outboxEventRepository.saveAll(events);
        return healthy && !events.isEmpty();
    }

    @Scheduled(initialDelayString = "${app.outbox.requeue-interval-ms:300000}",
            fixedDelayString = "${app.outbox.requeue-interval-ms:300000}")
    @Transactional
    public void requeueFailedEvents() {
        int requeued = outboxEventRepository.requeue(OutboxStatus.FAILED, OutboxStatus.PENDING);
        if (requeued > 0) {
            log.info("{} event outbox yang gagal dijadwalkan ulang", requeued);
        }
    }

    private void fail(OutboxEvent event, Exception ex) {
        Throwable cause = ex.getCause() == null ? ex : ex.getCause();
        String message = String.valueOf(cause.getMessage());
        int attempts = event.getAttempts() + 1;
        event.setAttempts(attempts);
        event.setLastError(message.length() <= 500 ? message : message.substring(0, 500));
        event.setStatus(attempts >= maxAttempts ? OutboxStatus.FAILED : OutboxStatus.PENDING);
        log.warn("Gagal publikasi outbox {} (attempt {}): {}", event.getId(), attempts, message);
    }

    // Versi sebelum V12 hanya mengenal satu topik dan tidak mengisi kolomnya.
    private static String topicOf(OutboxEvent event) {
        return event.getTopic() == null ? PointsAwardedEvent.TOPIC : event.getTopic();
    }

    private static String keyOf(OutboxEvent event) {
        return event.getEventKey() == null ? event.getAggregateId() : event.getEventKey();
    }
}
