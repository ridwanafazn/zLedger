package com.kiosq.zledger.procurement;

import com.kiosq.zledger.domain.events.StockMovedEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.UUID;

/**
 * Pemicu perhitungan restock: event stok beberapa detik setelah barang bergerak, dan pemeriksaan berkala untuk yang
 * terlewat, termasuk selama Kafka mati.
 */
@Component
@RequiredArgsConstructor
@Slf4j
class ReplenishmentJob {

    private final ReplenishmentService replenishment;
    private final ObjectMapper objectMapper;

    @KafkaListener(id = "replenishment", idIsGroup = false, topics = StockMovedEvent.TOPIC)
    void stockMoved(@Payload String payload, Acknowledgment acknowledgment) {
        JsonNode event = objectMapper.readTree(payload);
        replenishment.evaluate(UUID.fromString(event.path("locationId").asString("")), event.path("sku").asString(""));
        acknowledgment.acknowledge();
    }

    @Scheduled(initialDelayString = "${app.replenishment.check-interval-ms:600000}",
            fixedDelayString = "${app.replenishment.check-interval-ms:600000}")
    int check() {
        int changed = replenishment.evaluateAll();
        if (changed > 0) {
            log.info("Pemeriksaan restock memperbarui {} usulan", changed);
        }
        return changed;
    }
}
