package com.kiosq.zledger.service.impl;

import org.springframework.jdbc.core.JdbcTemplate;
import com.kiosq.zledger.support.TestStores;
import com.kiosq.zledger.domain.entities.Account;
import com.kiosq.zledger.domain.enums.AccountType;
import com.kiosq.zledger.domain.enums.Currency;
import com.kiosq.zledger.dto.CheckoutRequest;
import com.kiosq.zledger.dto.CheckoutRequest.TenderDetail;
import com.kiosq.zledger.repository.AccountRepository;
import com.kiosq.zledger.service.LedgerService;
import com.kiosq.zledger.support.TestRedis;
import com.kiosq.zledger.dto.CheckoutResponse;
import com.kiosq.zledger.infrastructure.IdempotencyRejectedException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Integration test konkurensi (Sprint B).
 * <p>
 * Membuktikan pessimistic locking benar-benar bekerja: dua transaksi paralel
 * yang masing-masing membutuhkan 150.000 dari saldo 200.000 tidak boleh
 * sama-sama berhasil (oversell) dan saldo tidak boleh negatif.
 * <p>
 * Dijalankan oleh maven-failsafe pada {@code mvn verify} (butuh Docker).
 */
@Testcontainers
@SpringBootTest
class LedgerConcurrencyIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:16-alpine")
            .withDatabaseName("finledger_concurrency")
            .withUsername("finledger")
            .withPassword("finledger_test_secret");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        TestRedis.register(registry);
        // Port mati: jangan sampai tes ikut mengambil event dari Kafka development
        registry.add("spring.kafka.bootstrap-servers", () -> "localhost:1");
    }

    @Autowired
    private LedgerService ledgerService;

    @Autowired
    private AccountRepository accountRepository;

    private String customerOwner;
    private String merchantOwner;
    private UUID customerAccountId;

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        // Owner unik per test agar tidak bentrok dengan unique constraint (owner_id, currency)
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        customerOwner = "concurrency-cust-" + suffix;
        merchantOwner = "concurrency-merch-" + suffix;
        TestStores.register(jdbc, merchantOwner);

        Account customer = accountRepository.save(Account.builder()
                .ownerId(customerOwner)
                .accountName("Concurrency Customer - IDR")
                .accountType(AccountType.LIABILITY)
                .currency(Currency.IDR)
                .balance(new BigDecimal("200000.00"))
                .build());
        customerAccountId = customer.getId();

        accountRepository.save(Account.builder()
                .ownerId(merchantOwner)
                .accountName("Concurrency Merchant - IDR")
                .accountType(AccountType.REVENUE)
                .currency(Currency.IDR)
                .balance(BigDecimal.ZERO)
                .build());
    }

    @Test
    @DisplayName("Concurrency: dua checkout paralel tidak boleh oversell dan saldo tidak negatif")
    void concurrentCheckoutsShouldNotOversell() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch startGate = new CountDownLatch(1);

        try {
            Future<Boolean> first = pool.submit(() -> attemptCheckout("concurrency-idem-a", startGate));
            Future<Boolean> second = pool.submit(() -> attemptCheckout("concurrency-idem-b", startGate));

            startGate.countDown();

            int successCount = (first.get(30, TimeUnit.SECONDS) ? 1 : 0)
                    + (second.get(30, TimeUnit.SECONDS) ? 1 : 0);

            // Hanya satu yang boleh berhasil (200.000 hanya cukup untuk satu transaksi 150.000)
            assertThat(successCount).isEqualTo(1);

            Account customerAfter = accountRepository.findById(customerAccountId).orElseThrow();
            assertThat(customerAfter.getBalance())
                    .isGreaterThanOrEqualTo(BigDecimal.ZERO)
                    .isEqualByComparingTo("50000.00");

            Account merchantAfter = accountRepository
                    .findAccountByOwnerIdAndCurrencyCustom(merchantOwner, Currency.IDR)
                    .orElseThrow();
            assertThat(merchantAfter.getBalance()).isEqualByComparingTo("150000.00");
        } finally {
            pool.shutdownNow();
        }
    }

    /**
     * Dipanggil tanpa header HTTP, jadi aspect Redis tidak ikut: sama seperti Redis yang baru kosong.
     */
    @Test
    @DisplayName("Kunci yang sama hanya menagih sekali walau Redis tidak mengingatnya")
    void sameKeyChargesOnceWithoutRedis() throws Exception {
        String key = "retry-" + UUID.randomUUID();
        ExecutorService pool = Executors.newFixedThreadPool(5);
        try {
            List<Future<CheckoutResponse>> attempts = new ArrayList<>();
            for (int i = 0; i < 5; i++) {
                attempts.add(pool.submit(() -> pay(key, "150000.00")));
            }
            Set<UUID> transactions = new HashSet<>();
            for (Future<CheckoutResponse> attempt : attempts) {
                transactions.add(attempt.get(30, TimeUnit.SECONDS).getTransactionId());
            }
            assertThat(transactions).hasSize(1);
        } finally {
            pool.shutdownNow();
        }

        // Saldo tersisa 50.000, jadi pembayaran baru pasti ditolak; percobaan ulang harus tetap berhasil.
        CheckoutResponse replay = pay(key, "150000.00");
        assertThat(replay.getStatus()).isEqualTo("SUCCESS");
        assertThat(replay.getPointsEarned()).isEqualByComparingTo("150");
        assertThat(replay.getBalanceRemaining()).isEqualByComparingTo("50000");
        assertThat(accountRepository.findById(customerAccountId).orElseThrow().getBalance())
                .isEqualByComparingTo("50000");

        assertThatThrownBy(() -> pay(key, "10000.00"))
                .isInstanceOf(IdempotencyRejectedException.class);
    }

    /** Dompet toko dibuat saat pembayaran pertamanya; yang datang bersamaan tidak boleh saling menggagalkan. */
    @Test
    @DisplayName("Pembayaran pertama ke toko baru boleh datang bersamaan")
    void firstPaymentsToNewStore() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(10);
        try {
            for (int round = 0; round < 10; round++) {
                merchantOwner = "baru-" + UUID.randomUUID().toString().substring(0, 8);
                TestStores.register(jdbc, merchantOwner);
                CountDownLatch start = new CountDownLatch(1);
                List<Future<CheckoutResponse>> payments = new ArrayList<>();
                for (int i = 0; i < 10; i++) {
                    payments.add(pool.submit(() -> {
                        start.await();
                        return pay("pertama-" + UUID.randomUUID(), "1000.00");
                    }));
                }
                start.countDown();
                for (Future<CheckoutResponse> payment : payments) {
                    assertThat(payment.get(30, TimeUnit.SECONDS).getStatus()).isEqualTo("SUCCESS");
                }
                assertThat(accountRepository.findAccountByOwnerIdAndCurrencyCustom(merchantOwner, Currency.IDR)
                        .orElseThrow().getBalance()).isEqualByComparingTo("10000");
            }
        } finally {
            pool.shutdownNow();
        }
    }

    private CheckoutResponse pay(String key, String amount) {
        return ledgerService.processMultiTenderPayment(CheckoutRequest.builder()
                .ownerId(customerOwner)
                .merchantId(merchantOwner)
                .totalAmount(new BigDecimal(amount))
                .currency(Currency.IDR)
                .idempotencyKey(key)
                .tenders(List.of(TenderDetail.builder()
                        .currency(Currency.IDR)
                        .amount(new BigDecimal(amount))
                        .build()))
                .build());
    }

    private boolean attemptCheckout(String idempotencyKey, CountDownLatch startGate) {
        try {
            startGate.await(10, TimeUnit.SECONDS);
            ledgerService.processMultiTenderPayment(CheckoutRequest.builder()
                    .ownerId(customerOwner)
                    .merchantId(merchantOwner)
                    .totalAmount(new BigDecimal("150000.00"))
                    .currency(Currency.IDR)
                    .idempotencyKey(idempotencyKey)
                    .tenders(List.of(TenderDetail.builder()
                            .currency(Currency.IDR)
                            .amount(new BigDecimal("150000.00"))
                            .description("Concurrent checkout")
                            .build()))
                    .build());
            return true;
        } catch (Exception ex) {
            return false;
        }
    }
}
