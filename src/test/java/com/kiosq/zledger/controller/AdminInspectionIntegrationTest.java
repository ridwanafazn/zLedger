package com.kiosq.zledger.controller;

import com.kiosq.zledger.domain.entities.OutboxEvent;
import com.kiosq.zledger.domain.enums.OutboxStatus;
import com.kiosq.zledger.infrastructure.security.JwtService;
import com.kiosq.zledger.repository.OutboxEventRepository;
import com.kiosq.zledger.support.TestRedis;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Endpoint inspeksi admin lewat rantai security, PostgreSQL, dan Redis sungguhan.
 */
@Testcontainers
@SpringBootTest(properties = {
        // Relay tidak boleh mengubah status event di tengah test
        "app.outbox.poll-interval-ms=3600000",
        "app.outbox.requeue-interval-ms=3600000"
})
@AutoConfigureMockMvc
class AdminInspectionIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:16-alpine");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        TestRedis.register(registry);
        // Port mati: jangan sampai tes ikut mengambil event dari Kafka development
        registry.add("spring.kafka.bootstrap-servers", () -> "localhost:1");
    }

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private JwtService jwtService;
    @Autowired
    private OutboxEventRepository outboxRepository;
    @Autowired
    private StringRedisTemplate redis;

    @BeforeEach
    void setUp() {
        outboxRepository.deleteAll();
        event(OutboxStatus.PUBLISHED, null);
        event(OutboxStatus.PUBLISHED, null);
        event(OutboxStatus.FAILED, "broker mati");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/outbox", "/outbox/summary", "/idempotency?key=x", "/metrics"})
    @DisplayName("Semua endpoint admin menolak tamu, pelanggan, dan merchant")
    void onlyAdminsGetIn(String path) throws Exception {
        mockMvc.perform(get("/api/v1/admin" + path)).andExpect(status().isUnauthorized());
        as("customer", "CUSTOMER", path).andExpect(status().isForbidden());
        as("merchant", "MERCHANT", path).andExpect(status().isForbidden());
        asAdmin(path).andExpect(status().isOk());
    }

    @Test
    @DisplayName("Swagger bisa dipakai login dan menampilkan kolom kunci idempotency")
    void apiDocsAreUsable() throws Exception {
        JsonNode docs = objectMapper.readTree(mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());

        assertThat(docs.at("/components/securitySchemes/bearerAuth/scheme").asText()).isEqualTo("bearer");
        assertThat(docs.at("/security/0").has("bearerAuth")).isTrue();
        for (String path : List.of("/ledger/checkout", "/settlements", "/users", "/vouchers/{voucherId}/redeem")) {
            JsonNode parameters = docs.get("paths").get("/api/v1" + path).get("post").get("parameters");
            assertThat(parameters.findValuesAsString("name")).contains("X-Idempotency-Key");
        }
    }

    @Test
    @DisplayName("Daftar outbox bisa disaring dan dibagi per halaman")
    void listsOutbox() throws Exception {
        asAdmin("/outbox?size=2").andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(2))
                .andExpect(jsonPath("$.page.totalElements").value(3))
                .andExpect(jsonPath("$.page.totalPages").value(2));

        asAdmin("/outbox?status=failed").andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].status").value("FAILED"))
                .andExpect(jsonPath("$.content[0].lastError").value("broker mati"));

        asAdmin("/outbox?page=-5&size=9999").andExpect(status().isOk())
                .andExpect(jsonPath("$.page.number").value(0))
                .andExpect(jsonPath("$.page.size").value(100));

        asAdmin("/outbox?status=ngawur").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_REQUEST"));
    }

    @Test
    @DisplayName("Ringkasan outbox menghitung event per status")
    void summarizesOutbox() throws Exception {
        asAdmin("/outbox/summary").andExpect(status().isOk())
                .andExpect(jsonPath("$.pending").value(0))
                .andExpect(jsonPath("$.published").value(2))
                .andExpect(jsonPath("$.failed").value(1))
                .andExpect(jsonPath("$.total").value(3));
    }

    @Test
    @DisplayName("Metrik ringkas berisi angka nyata, dan dead letter menjawab 503 saat Kafka mati")
    void metricsAndDeadLetters() throws Exception {
        asAdmin("/metrics").andExpect(status().isOk())
                .andExpect(jsonPath("$.db.max").value(org.hamcrest.Matchers.greaterThan(0)))
                .andExpect(jsonPath("$.jvm.heapUsedMb").value(org.hamcrest.Matchers.greaterThan(1.0)))
                .andExpect(jsonPath("$.checkout.count").isNumber())
                .andExpect(jsonPath("$.fetchedAt").isString());

        asAdmin("/dead-letters").andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.errorCode").value("SERVICE_UNAVAILABLE"));
    }

    @Test
    @DisplayName("Inspeksi idempotency menampilkan respons tersimpan untuk kunci itu saja")
    void inspectsOneKey() throws Exception {
        String key = UUID.randomUUID().toString();
        store("Svc.selesai:" + key, "fp-1\n{\"status\":\"SUCCESS\"}");
        store("Svc.berjalan:" + key, "fp-2");

        JsonNode entries = objectMapper.readTree(asAdmin("/idempotency?key=" + key)
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).get("entries");
        Map<String, JsonNode> byScope = new HashMap<>();
        entries.forEach(entry -> byScope.put(entry.get("scope").asText(), entry));

        assertThat(byScope).containsOnlyKeys("Svc.selesai", "Svc.berjalan");
        assertThat(byScope.get("Svc.selesai").at("/cachedResponse/status").asText()).isEqualTo("SUCCESS");
        assertThat(byScope.get("Svc.selesai").get("fingerprint").asText()).isEqualTo("fp-1");
        assertThat(byScope.get("Svc.berjalan").path("cachedResponse").isObject()).isFalse();
        assertThat(byScope.get("Svc.berjalan").get("fingerprint").asText()).isEqualTo("fp-2");

        asAdmin("/idempotency?key=tidak-ada").andExpect(jsonPath("$.entries.length()").value(0));
        asAdmin("/idempotency?key=*").andExpect(jsonPath("$.entries.length()").value(0));
    }

    private void store(String suffix, String value) {
        redis.opsForValue().set("finledger:idempotency:" + suffix, value, Duration.ofMinutes(5));
    }

    private void event(OutboxStatus status, String error) {
        outboxRepository.save(OutboxEvent.builder()
                .aggregateType("JOURNAL_TRANSACTION").aggregateId(UUID.randomUUID().toString())
                .eventType("POINTS_AWARDED").payload("{}").status(status).lastError(error).build());
    }

    private ResultActions asAdmin(String path) throws Exception {
        return as("admin", "ADMIN", path);
    }

    private ResultActions as(String username, String role, String path) throws Exception {
        return mockMvc.perform(get(java.net.URI.create("/api/v1/admin" + path))
                .header("Authorization", "Bearer " + jwtService.generateToken(username, List.of(role))));
    }
}
