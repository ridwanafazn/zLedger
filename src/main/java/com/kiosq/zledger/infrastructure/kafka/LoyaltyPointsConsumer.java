package com.kiosq.zledger.infrastructure.kafka;

import com.kiosq.zledger.domain.events.PointsAwardedEvent;
import com.kiosq.zledger.service.LedgerService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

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
    private final ObjectMapper objectMapper;

    @KafkaListener(id = "loyalty-points", idIsGroup = false, topics = PointsAwardedEvent.TOPIC)
    public void consumePointsAwarded(@Payload String payload, Acknowledgment acknowledgment) {
        // Hanya id transaksi yang dibaca: jumlah poin selalu dihitung ulang dari ledger.
        String transactionId = objectMapper.readTree(payload).path("transactionId").asString("");
        if (!ledgerService.awardPoints(UUID.fromString(transactionId))) {
            log.info("Event poin untuk transaksi {} dilewati (sudah diproses, di-refund, atau tanpa poin)",
                    transactionId);
        }
        acknowledgment.acknowledge();
    }
}
