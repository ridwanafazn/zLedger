package com.kiosq.zledger.events;

import com.kiosq.zledger.domain.events.PointsAwardedEvent;
import com.kiosq.zledger.domain.events.ProductChangedEvent;
import com.kiosq.zledger.domain.events.StockMovedEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.json.JsonTest;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Bentuk event sama dengan contoh di docs/events, dengan ObjectMapper yang dipakai aplikasi. */
@JsonTest
class EventContractTest {

    @Autowired
    private ObjectMapper json;

    @Test
    @DisplayName("Setiap event sama persis dengan kontraknya, dan field tambahan dari versi mendatang diabaikan")
    void matchesTheContract() throws Exception {
        Map<String, Class<?>> events = Map.of(
                PointsAwardedEvent.TOPIC, PointsAwardedEvent.class,
                StockMovedEvent.TOPIC, StockMovedEvent.class,
                ProductChangedEvent.TOPIC, ProductChangedEvent.class,
                "order-events", Class.forName("com.kiosq.zledger.order.OrderEvent"));
        for (Map.Entry<String, Class<?>> event : events.entrySet()) {
            JsonNode example = json.readTree(Path.of("docs/events", event.getKey() + ".v1.json").toFile());
            ObjectNode future = ((ObjectNode) example.deepCopy()).put("fieldBaru", "nilai");
            Object read = json.readValue(json.writeValueAsString(future), event.getValue());
            assertThat(json.readTree(json.writeValueAsString(read))).as(event.getKey()).isEqualTo(example);
        }
    }
}
