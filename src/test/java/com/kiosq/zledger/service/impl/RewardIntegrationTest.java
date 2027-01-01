package com.kiosq.zledger.service.impl;

import org.springframework.jdbc.core.JdbcTemplate;
import com.kiosq.zledger.support.TestStores;
import com.kiosq.zledger.domain.entities.Account;
import com.kiosq.zledger.domain.entities.OutboxEvent;
import com.kiosq.zledger.domain.enums.AccountType;
import com.kiosq.zledger.domain.enums.Currency;
import com.kiosq.zledger.domain.enums.EntryType;
import com.kiosq.zledger.domain.enums.OutboxStatus;
import com.kiosq.zledger.domain.events.PointsAwardedEvent;
import com.kiosq.zledger.dto.CheckoutRequest;
import com.kiosq.zledger.dto.CheckoutRequest.TenderDetail;
import com.kiosq.zledger.dto.CheckoutResponse;
import com.kiosq.zledger.infrastructure.kafka.DeadLetterService;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import com.kiosq.zledger.infrastructure.outbox.OutboxRelay;
import com.kiosq.zledger.repository.AccountRepository;
import com.kiosq.zledger.repository.JournalTransactionRepository;
import com.kiosq.zledger.repository.OutboxEventRepository;
import com.kiosq.zledger.service.LedgerService;
import com.kiosq.zledger.support.TestRedis;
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
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.Duration;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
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
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:16-alpine");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        TestRedis.register(registry);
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
    private KafkaTemplate<String, String> kafka;
    @Autowired
    private ConsumerFactory<String, String> consumerFactory;
    @Autowired
    private DeadLetterService deadLetters;

    private String customer;

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        TestStores.register(jdbc, "reward-merchant");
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
        long before = waiting();
        kafka.send(PointsAwardedEvent.TOPIC, "a", "{\"transactionId\":\"" + UUID.randomUUID() + "\"}").join();
        kafka.send(PointsAwardedEvent.TOPIC, "b", "{\"transactionId\":\"bukan-uuid\"}").join();
        kafka.send(PointsAwardedEvent.TOPIC, "c", "bukan json").join();

        CheckoutResponse payment = checkout(25_999, 200);

        assertThat(payment.getPointsEarned()).isEqualByComparingTo("25");
        awaitReward(payment);
        assertThat(points()).isEqualByComparingTo("825");
        assertThat(waiting()).isEqualTo(before + 3);
    }

    @Test
    @DisplayName("Pesan di .dlt yang dikirim ulang diproses, lalu tidak terhitung lagi")
    void replaysDeadLetters() {
        CheckoutResponse payment = checkout(500, 0);
        CheckoutResponse rewarded = checkout(7_000, 0);
        awaitReward(rewarded);
        ledgerService.reverseTransaction(rewarded.getTransactionId(), "batal");
        kafka.send(PointsAwardedEvent.TOPIC + ".dlt", "x",
                "{\"transactionId\":\"" + payment.getTransactionId() + "\"}").join();
        kafka.send(PointsAwardedEvent.TOPIC + ".dlt", "y", "bukan json").join();

        assertThat(deadLetters.replay(PointsAwardedEvent.TOPIC).replayed()).isGreaterThanOrEqualTo(2);

        // Yang rusak kembali ke .dlt; yang sah selesai.
        await().atMost(Duration.ofSeconds(20)).until(() -> waiting() >= 1);
        assertThatThrownBy(() -> deadLetters.replay("topik-lain")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("Pesan versi lama dengan header nama class Java tetap terbaca")
    void readsMessagesFromPreviousVersion() {
        CheckoutResponse payment = checkout(4_000, 0);
        ProducerRecord<String, String> old = new ProducerRecord<>(PointsAwardedEvent.TOPIC, "old",
                "{\"transactionId\":\"" + payment.getTransactionId() + "\",\"awardedAt\":[2026,12,1,8,0]}");
        old.headers().add("__TypeId__",
                "com.alfagift.finledger.domain.events.PointsAwardedEvent".getBytes(StandardCharsets.UTF_8));
        long before = waiting();
        kafka.send(old).join();
        awaitReward(payment);

        CheckoutResponse next = checkout(1_000, 0);
        awaitReward(next);
        assertThat(waiting()).isEqualTo(before);
    }

    @Test
    @DisplayName("Empat relay bersamaan: 200 event terkirim tepat sekali dan berurutan per kunci")
    void concurrentRelaysNeitherDuplicateNorReorder() throws Exception {
        String topic = "relay-" + UUID.randomUUID();
        List<OutboxEvent> events = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            events.add(OutboxEvent.builder().topic(topic).eventKey(topic.substring(6, 14) + i % 20)
                    .aggregateType("T").aggregateId("a").eventType("T").payload(String.valueOf(i)).build());
        }
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try (Consumer<String, String> consumer = consumerFactory.createConsumer(topic, null)) {
            outboxRepository.saveAll(events);
            List<Callable<Object>> relays = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                relays.add(Executors.callable(outboxRelay::publishPendingEvents));
            }
            for (Future<Object> result : pool.invokeAll(relays)) {
                result.get();
            }
            await().atMost(Duration.ofSeconds(20)).until(() -> outboxRepository.findAllById(
                    events.stream().map(OutboxEvent::getId).toList()).stream()
                    .allMatch(event -> event.getStatus() == OutboxStatus.PUBLISHED));

            consumer.subscribe(List.of(topic));
            Map<String, List<Integer>> received = new HashMap<>();
            await().atMost(Duration.ofSeconds(20)).until(() -> {
                consumer.poll(Duration.ofMillis(500)).forEach(message -> received
                        .computeIfAbsent(message.key(), key -> new ArrayList<>())
                        .add(Integer.valueOf(message.value())));
                return received.values().stream().mapToInt(List::size).sum() >= 200;
            });
            assertThat(consumer.poll(Duration.ofSeconds(1))).isEmpty();
            assertThat(received).hasSize(20).allSatisfy((key, order) ->
                    assertThat(order).hasSize(10).isSorted());
        } finally {
            pool.shutdownNow();
        }
    }

    private long waiting() {
        return deadLetters.list().getFirst().waiting();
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
