package com.alfagift.finledger.infrastructure.kafka;

import com.alfagift.finledger.domain.events.PointsAwardedEvent;
import com.alfagift.finledger.service.LedgerService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Service;

import java.util.UUID;

/**
 * Mengkreditkan A_Poin untuk setiap pembayaran dari topik {@code loyalty-points-awarded}.
 * <p>
 * Pengiriman bersifat at-least-once: ack baru dikirim setelah jurnal REWARD ter-commit, dan
 * {@link LedgerService#awardPoints} mengabaikan event ganda.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class LoyaltyPointsConsumer {

    private final LedgerService ledgerService;

    @KafkaListener(topics = "${kafka.topic.points-awarded:loyalty-points-awarded}",
            groupId = "${spring.kafka.consumer.group-id:finledger-engine}")
    public void consumePointsAwarded(PointsAwardedEvent event, Acknowledgment acknowledgment) {
        boolean awarded = ledgerService.awardPoints(UUID.fromString(event.getTransactionId()));
        if (!awarded) {
            log.info("Event poin untuk transaksi {} dilewati (sudah diproses, di-refund, atau tanpa poin)",
                    event.getTransactionId());
        }
        acknowledgment.acknowledge();
    }
}
