package com.kiosq.zledger.service.impl;

import org.springframework.jdbc.core.JdbcTemplate;
import com.kiosq.zledger.support.TestStores;
import com.kiosq.zledger.domain.entities.Account;
import com.kiosq.zledger.domain.enums.AccountType;
import com.kiosq.zledger.domain.enums.Currency;
import com.kiosq.zledger.dto.CheckoutRequest;
import com.kiosq.zledger.dto.CheckoutRequest.TenderDetail;
import com.kiosq.zledger.dto.CheckoutResponse;
import com.kiosq.zledger.dto.PaymentProofDownload;
import com.kiosq.zledger.dto.PaymentProofResponse;
import com.kiosq.zledger.repository.AccountRepository;
import com.kiosq.zledger.repository.PaymentProofRepository;
import com.kiosq.zledger.service.LedgerService;
import com.kiosq.zledger.service.PaymentProofService;
import com.kiosq.zledger.support.TestRedis;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import org.springframework.boot.test.web.server.LocalManagementPort;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Integration test Fase J (bukti bayar) + Fase K (endpoint Prometheus).
 * <p>
 * Storage memakai filesystem pada direktori sementara sehingga tidak butuh MinIO,
 * namun jalur kode yang diuji identik dengan {@code StorageConfig}.
 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@Transactional
class PaymentProofIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:16-alpine")
            .withDatabaseName("finledger_proof")
            .withUsername("finledger")
            .withPassword("finledger_test_secret");

    private static final Path BLOB_DIR = Path.of(System.getProperty("java.io.tmpdir"), "finledger-proof-it");

    private static final byte[] PNG_BYTES = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==");

    @LocalManagementPort
    private int managementPort;

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        TestRedis.register(registry);
        // Port mati: jangan sampai tes ikut mengambil event dari Kafka development
        registry.add("spring.kafka.bootstrap-servers", () -> "localhost:1");
        registry.add("app.storage.type", () -> "local");
        registry.add("app.storage.local-base-path", BLOB_DIR::toString);
        registry.add("app.storage.max-file-size-bytes", () -> "1024");
    }

    @Autowired
    private PaymentProofService paymentProofService;

    @Autowired
    private PaymentProofRepository paymentProofRepository;

    @Autowired
    private LedgerService ledgerService;

    @Autowired
    private AccountRepository accountRepository;

    @Autowired
    private MockMvc mockMvc;

    private String suffix;
    private UUID transactionId;

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        suffix = UUID.randomUUID().toString().substring(0, 8);
        TestStores.register(jdbc, "proof-merchant-" + suffix);

        accountRepository.save(Account.builder()
                .ownerId("proof-cust-" + suffix)
                .accountName("Proof Customer")
                .accountType(AccountType.LIABILITY)
                .currency(Currency.IDR)
                .balance(new BigDecimal("50000.0000"))
                .openingBalance(new BigDecimal("50000.0000"))
                .build());

        CheckoutResponse checkout = ledgerService.processMultiTenderPayment(CheckoutRequest.builder()
                .ownerId("proof-cust-" + suffix)
                .merchantId("proof-merchant-" + suffix)
                .totalAmount(new BigDecimal("10000.00"))
                .currency(Currency.IDR)
                .idempotencyKey("proof-checkout-" + suffix)
                .tenders(List.of(TenderDetail.builder()
                        .currency(Currency.IDR)
                        .amount(new BigDecimal("10000.00"))
                        .description("proof integration")
                        .build()))
                .build());
        transactionId = checkout.getTransactionId();
    }

    @Test
    @DisplayName("Unggah → metadata di DB → unduh → hapus")
    void uploadDownloadDeleteRoundTrip() throws IOException {
        String uploader = "proof-cust-" + suffix;
        MockMultipartFile file = new MockMultipartFile("file", "bukti.png", "image/png", PNG_BYTES);

        PaymentProofResponse uploaded = paymentProofService.upload(transactionId, file, uploader);

        assertThat(uploaded.getId()).isNotNull();
        assertThat(paymentProofRepository.findById(uploaded.getId())).isPresent();
        assertThat(paymentProofRepository.findByTransactionIdOrderByCreatedAtAsc(transactionId)).hasSize(1);
        assertThat(uploaded.getChecksumSha256()).hasSize(64);

        PaymentProofDownload payload = paymentProofService.download(uploaded.getId(), uploader, false);
        assertThat(payload.content().readAllBytes()).isEqualTo(PNG_BYTES);
        payload.content().close();

        paymentProofService.delete(uploaded.getId());        assertThat(paymentProofRepository.findById(uploaded.getId())).isEmpty();
    }

    @Test
    @DisplayName("Endpoint /actuator/prometheus mengekspos metrik bisnis FinLedger")
    void prometheusEndpointShouldExposeBusinessMetrics() throws Exception {
        String uploader = "proof-cust-" + suffix;
        paymentProofService.upload(transactionId,
                new MockMultipartFile("file", "bukti.png", "image/png", PNG_BYTES), uploader);

        // Metrik hanya ada di port manajemen; port API yang diteruskan proxy menjawab 404.
        mockMvc.perform(get("/actuator/prometheus")).andExpect(status().isNotFound());
        String body = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + managementPort + "/actuator/prometheus")).build(),
                HttpResponse.BodyHandlers.ofString()).body();

        assertThat(body).contains("finledger_payment_proof_uploaded_total");
        assertThat(body).contains("jvm_memory_used_bytes");
    }
}
