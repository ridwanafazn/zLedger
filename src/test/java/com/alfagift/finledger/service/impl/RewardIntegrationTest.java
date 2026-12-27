package com.alfagift.finledger.service.impl;

import com.alfagift.finledger.domain.entities.Account;
import com.alfagift.finledger.domain.entities.OutboxEvent;
import com.alfagift.finledger.domain.enums.AccountType;
import com.alfagift.finledger.domain.enums.Currency;
import com.alfagift.finledger.domain.enums.EntryType;
import com.alfagift.finledger.domain.enums.OutboxStatus;
import com.alfagift.finledger.domain.events.PointsAwardedEvent;
import com.alfagift.finledger.dto.CheckoutRequest;
import com.alfagift.finledger.dto.CheckoutRequest.TenderDetail;
import com.alfagift.finledger.dto.CheckoutResponse;
import com.alfagift.finledger.infrastructure.kafka.LoyaltyPointsProducer;
import com.alfagift.finledger.infrastructure.outbox.OutboxRelay;
import com.alfagift.finledger.repository.AccountRepository;
import com.alfagift.finledger.repository.JournalTransactionRepository;
import com.alfagift.finledger.repository.OutboxEventRepository;
import com.alfagift.finledger.service.LedgerService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

/**
 * Earn points dari ujung ke ujung: checkout, outbox, Kafka (embedded), consumer, jurnal REWARD,
 * dan penarikan poin saat refund.
 */
@Testcontainers
@SpringBootTest(properties = "app.outbox.poll-interval-ms=200")
@EmbeddedKafka(partitions = 1, bootstrapServersProperty = "spring.kafka.bootstrap-servers")
class RewardIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Container
    static GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
    }

    @Autowired
    private LedgerService ledgerService;
    @Autowired
    private AccountRepository accountRepository;
    @Autowired
    private JournalTransactionRepository journalRepository;
    @Autowired
    private OutboxEventRepository outboxRepository;
    @Autowired
    private OutboxRelay outboxRelay;
    @Autowired
    private LoyaltyPointsProducer producer;

    private String customer;

    @BeforeEach
    void setUp() {
        customer = "reward-" + UUID.randomUUID();
        createWallet(Currency.IDR, "100000");
        createWallet(Currency.A_POIN, "1000");
    }

    @AfterEach
    void ledgerStaysReconciled() {
        assertThat(accountRepository.findBalanceMismatches(EntryType.CREDIT)).isEmpty();
        assertThat(journalRepository.findUnbalancedJournals(EntryType.DEBIT)).isEmpty();
    }

    @Test
    @DisplayName("Checkout campuran: poin hanya dari bagian IDR, dan event rusak tidak menghentikan consumer")
    void earnsPointsFromIdrThroughKafka() {
        producer.sendPointsAwardedAndWait(PointsAwardedEvent.builder()
                .transactionId(UUID.randomUUID().toString()).build());
        producer.sendPointsAwardedAndWait(PointsAwardedEvent.builder().transactionId("bukan-uuid").build());

        CheckoutResponse payment = checkout(25_999, 200);

        assertThat(payment.getPointsEarned()).isEqualByComparingTo("25");
        awaitReward(payment);
        assertThat(points()).isEqualByComparingTo("825");
    }

    @Test
    @DisplayName("Di bawah Rp1.000 tidak ada poin")
    void belowOnePointEarnsNothing() {
        CheckoutResponse payment = checkout(999, 0);

        assertThat(payment.getPointsEarned()).isEqualByComparingTo("0");
        assertThat(ledgerService.awardPoints(payment.getTransactionId())).isFalse();
        assertThat(points()).isEqualByComparingTo("1000");
    }

    @Test
    @DisplayName("Event yang sama diproses bersamaan hanya memberi poin sekali")
    void duplicateEventsAwardOnce() throws Exception {
        CheckoutResponse payment = checkout(10_000, 0);
        ExecutorService pool = Executors.newFixedThreadPool(5);
        try {
            List<Callable<Boolean>> calls = new ArrayList<>();
            for (int i = 0; i < 5; i++) {
                calls.add(() -> ledgerService.awardPoints(payment.getTransactionId()));
            }
            int awarded = 0;
            for (Future<Boolean> result : pool.invokeAll(calls)) {
                awarded += result.get() ? 1 : 0;
            }
            assertThat(awarded).isLessThanOrEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
        assertThat(points()).isEqualByComparingTo("1010");
    }

    @Test
    @DisplayName("Refund campuran mengembalikan kedua saldo persis ke posisi awal")
    void refundRestoresBothBalances() {
        CheckoutResponse payment = checkout(30_000, 400);
        awaitReward(payment);

        var refund = ledgerService.reverseTransaction(payment.getTransactionId(), "barang dikembalikan");

        assertThat(refund.getPointsRevoked()).isEqualByComparingTo("30");
        assertThat(points()).isEqualByComparingTo("1000");
        assertThat(balance(Currency.IDR)).isEqualByComparingTo("100000");
        assertThat(ledgerService.awardPoints(payment.getTransactionId())).isFalse();
        assertThatThrownBy(() -> ledgerService.reverseTransaction(payment.getTransactionId(), "dobel"))
                .hasMessageContaining("sudah pernah dibalik");
    }

    @Test
    @DisplayName("Refund sebelum event poin diproses: poin tidak pernah tertinggal")
    void refundBeforeAwardLeavesNoPoints() {
        CheckoutResponse payment = checkout(30_000, 0);
        ledgerService.reverseTransaction(payment.getTransactionId(), "batal");

        assertThat(ledgerService.awardPoints(payment.getTransactionId())).isFalse();
        assertThat(points()).isEqualByComparingTo("1000");
    }

    @Test
    @DisplayName("Poin yang sudah terpakai tetap ditarik sehingga saldo poin menjadi negatif")
    void refundAfterPointsAreSpentGoesNegative() {
        CheckoutResponse payment = checkout(50_000, 0);
        awaitReward(payment);
        checkout(0, 1_050);

        ledgerService.reverseTransaction(payment.getTransactionId(), "barang dikembalikan");

        assertThat(points()).isEqualByComparingTo("-50");
    }

    @Test
    @DisplayName("Reward yang sudah dibalik manual tidak ditarik dua kali")
    void manuallyReversedRewardIsNotRevokedTwice() {
        CheckoutResponse payment = checkout(20_000, 0);
        awaitReward(payment);
        UUID reward = journalRepository.findByIdempotencyKey("REWARD-" + payment.getTransactionId())
                .orElseThrow().getId();
        ledgerService.reverseTransaction(reward, "koreksi");

        var refund = ledgerService.reverseTransaction(payment.getTransactionId(), "refund");

        assertThat(refund.getPointsRevoked()).isEqualByComparingTo("0");
        assertThat(points()).isEqualByComparingTo("1000");
    }

    @Test
    @DisplayName("Event outbox yang FAILED dikirim ulang")
    void failedOutboxEventsAreRetried() {
        CheckoutResponse payment = checkout(500, 0);
        OutboxEvent failed = outboxRepository.save(OutboxEvent.builder()
                .aggregateType("JOURNAL_TRANSACTION").aggregateId(payment.getTransactionId().toString())
                .eventType("POINTS_AWARDED")
                .payload("{\"transactionId\":\"" + payment.getTransactionId() + "\"}")
                .status(OutboxStatus.FAILED).attempts(5).build());

        outboxRelay.requeueFailedEvents();

        await().atMost(Duration.ofSeconds(20)).until(() -> outboxRepository.findById(failed.getId())
                .orElseThrow().getStatus() == OutboxStatus.PUBLISHED);
    }

    private void awaitReward(CheckoutResponse payment) {
        await().atMost(Duration.ofSeconds(30)).until(() ->
                journalRepository.existsByIdempotencyKey("REWARD-" + payment.getTransactionId()));
    }

    private CheckoutResponse checkout(long idr, long points) {
        List<TenderDetail> tenders = new ArrayList<>();
        if (idr > 0) {
            tenders.add(TenderDetail.builder().currency(Currency.IDR).amount(BigDecimal.valueOf(idr)).build());
        }
        if (points > 0) {
            tenders.add(TenderDetail.builder().currency(Currency.A_POIN).amount(BigDecimal.valueOf(points)).build());
        }
        return ledgerService.processMultiTenderPayment(CheckoutRequest.builder()
                .ownerId(customer).merchantId("reward-merchant")
                .totalAmount(BigDecimal.valueOf(idr + points))
                .currency(idr > 0 ? Currency.IDR : Currency.A_POIN)
                .idempotencyKey(UUID.randomUUID().toString())
                .tenders(tenders)
                .build());
    }

    private void createWallet(Currency currency, String balance) {
        accountRepository.save(Account.builder()
                .ownerId(customer).accountName("Dompet " + currency)
                .accountType(AccountType.LIABILITY).currency(currency)
                .balance(new BigDecimal(balance)).openingBalance(new BigDecimal(balance))
                .build());
    }

    private BigDecimal points() {
        return balance(Currency.A_POIN);
    }

    private BigDecimal balance(Currency currency) {
        return accountRepository.findAccountByOwnerIdAndCurrencyCustom(customer, currency)
                .orElseThrow().getBalance();
    }
}
