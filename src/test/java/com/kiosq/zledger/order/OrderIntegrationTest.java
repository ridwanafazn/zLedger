package com.kiosq.zledger.order;

import com.kiosq.zledger.domain.enums.Currency;
import com.kiosq.zledger.infrastructure.security.JwtService;
import com.kiosq.zledger.service.LedgerService;
import com.kiosq.zledger.service.ReconciliationService;
import com.kiosq.zledger.service.SettlementService;
import com.kiosq.zledger.support.TestRedis;
import com.kiosq.zledger.support.TestStores;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Pesanan lewat HTTP sungguhan: rebutan stok, pembayaran, kedaluwarsa, voucher, dan pengembalian.
 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "app.outbox.poll-interval-ms=3600000",
        "app.order.expiry-interval-ms=3600000",
        "app.settlement.close-delay=0s"
})
class OrderIntegrationTest {

    private static final String RICE = "beras-pandan-5kg";
    private static final String EGG = "telur-ayam-1kg";
    private static final String BUNDLE = "paket-sarapan";
    private static final long RICE_PRICE = 72_000;
    private static final long BUNDLE_PRICE = 59_500;

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:16-alpine");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        TestRedis.register(registry);
        registry.add("spring.kafka.bootstrap-servers", () -> "localhost:1");
    }

    private final HttpClient http = HttpClient.newHttpClient();
    @LocalServerPort
    private int port;
    @Autowired
    private JwtService jwt;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private OrderExpiryJob expiryJob;
    @Autowired
    private LedgerService ledger;
    @Autowired
    private SettlementService settlements;
    @Autowired
    private ReconciliationService reconciliation;
    @Autowired
    private TransactionTemplate transaction;

    private UUID store;
    private String storeOwner;
    private String buyer;

    private record Reply(int status, JsonNode body) {
        String text(String field) {
            return body.path(field).asString("");
        }
    }

    @BeforeEach
    void setUp() {
        String id = UUID.randomUUID().toString().substring(0, 8);
        storeOwner = "store-" + id;
        store = TestStores.register(jdbc, storeOwner);
        buyer = "pembeli-" + id;
        fund(buyer, 1_000_000, 20_000);
        for (String sku : List.of(RICE, EGG, "indomie-goreng-5", "susu-ultra-1l")) {
            stock(sku, 100);
        }
    }

    @Test
    @DisplayName("1.000 pembeli berebut 100 barang: tepat 100 pesanan dibayar, 900 ditolak, stok tidak pernah minus")
    void thousandBuyersHundredItems() throws Exception {
        String prefix = buyer + "-";
        for (int i = 0; i < 1_000; i++) {
            fund(prefix + i, 100_000, 0);
        }
        List<String> results = race(1_000, 100, i -> {
            Reply order = order(prefix + i, "rebutan", RICE_PRICE, null, item(RICE, 1));
            if (order.status() != 201) {
                return order.text("errorCode");
            }
            return pay(prefix + i, order.text("id"), RICE_PRICE, 0).text("status");
        });

        assertThat(results.stream().filter("PAID"::equals)).hasSize(100);
        assertThat(results.stream().filter("STOCK_INSUFFICIENT"::equals)).hasSize(900);
        assertThat(count("SELECT count(*) FROM orders WHERE location_id = ?", store)).isEqualTo(100);
        assertThat(count("SELECT count(*) FROM journal_transactions j JOIN orders o ON j.idempotency_key = 'ORDER-PAY-' || o.id"
                + " WHERE o.location_id = ?", store)).isEqualTo(100);
        assertThat(balance(storeOwner, "IDR")).isEqualTo(100 * RICE_PRICE);
        assertThat(stockOf(RICE)).containsExactly(100, 100);
        assertBooksBalance();
    }

    @Test
    @DisplayName("Kunci yang sama dan bayar berulang: satu pesanan, satu tagihan")
    void retriesChargeOnce() throws Exception {
        List<String> ids = race(20, 20, i -> order(buyer, "sekali", RICE_PRICE, null, item(RICE, 1)).text("id"));
        assertThat(ids.stream().distinct()).hasSize(1).doesNotContain("");
        List<String> paid = race(20, 20, i -> pay(buyer, ids.getFirst(), RICE_PRICE, 0).text("status"));
        assertThat(paid).containsOnly("PAID");
        assertThat(balance(buyer, "IDR")).isEqualTo(1_000_000 - RICE_PRICE);

        Reply other = order(buyer, "sekali", 2 * RICE_PRICE, null, item(RICE, 2));
        assertThat(other.status()).isEqualTo(409);
        assertThat(other.text("errorCode")).isEqualTo("IDEMPOTENCY_REJECTED");
        assertThat(pay(buyer, ids.getFirst(), RICE_PRICE - 1, 1).status()).isEqualTo(409);
        assertBooksBalance();
    }

    @Test
    @DisplayName("Bayar tepat saat batas waktu: tepat satu yang menang, stok dan uang mengikuti pemenangnya")
    void payingRacesWithExpiry() throws Exception {
        int paid = 0;
        for (int i = 0; i < 25; i++) {
            String id = order(buyer, "batas-" + i, 28_000, null, item(EGG, 1)).text("id");
            jdbc.update("UPDATE orders SET expires_at = now() + interval '15 milliseconds' WHERE id = ?::uuid", id);
            CompletableFuture<Reply> payment = CompletableFuture.supplyAsync(() -> pay(buyer, id, 28_000, 0));
            while (!payment.isDone()) {
                expiryJob.expireDue();
            }
            Thread.sleep(20);
            expiryJob.expireDue();
            String status = get(buyer, "/orders/" + id).text("status");
            assertThat(status).isEqualTo(payment.get().status() == 200 ? "PAID" : "EXPIRED");
            if (payment.get().status() != 200) {
                assertThat(payment.get().text("errorCode")).isEqualTo("ORDER_EXPIRED");
            }
            paid += "PAID".equals(status) ? 1 : 0;
        }
        assertThat(balance(buyer, "IDR")).isEqualTo(1_000_000 - paid * 28_000L);
        assertThat(stockOf(EGG)).containsExactly(100, paid);
        assertBooksBalance();
    }

    @Test
    @DisplayName("Pesanan tidak dibayar: stok dan voucher kembali; batal juga; maksimal 5 pesanan terbuka")
    void unpaidOrdersGiveEverythingBack() throws Exception {
        String coupon = coupon(10_000, 50_000);
        String expired = order(buyer, "a", RICE_PRICE - 10_000, coupon, item(RICE, 1)).text("id");
        Reply reused = order(buyer, "b", RICE_PRICE - 10_000, coupon, item(RICE, 1));
        assertThat(reused.status()).isEqualTo(409);
        assertThat(stockOf(RICE)).containsExactly(100, 1);

        jdbc.update("UPDATE orders SET expires_at = now() - interval '1 second' WHERE id = ?::uuid", expired);
        assertThat(pay(buyer, expired, RICE_PRICE - 10_000, 0).text("errorCode")).isEqualTo("ORDER_EXPIRED");
        assertThat(expiryJob.expireDue()).isEqualTo(1);
        assertThat(stockOf(RICE)).containsExactly(100, 0);

        String cancelled = order(buyer, "c", RICE_PRICE - 10_000, coupon, item(RICE, 1)).text("id");
        assertThat(post(buyer, "/orders/" + cancelled + "/cancel", "").text("status")).isEqualTo("CANCELLED");
        assertThat(post(buyer, "/orders/" + cancelled + "/cancel", "").status()).isEqualTo(200);
        assertThat(pay(buyer, cancelled, RICE_PRICE - 10_000, 0).status()).isEqualTo(409);
        assertThat(get(buyer, "/vouchers/mine").body().get(0).get("usable").asBoolean()).isTrue();

        for (int i = 0; i < 5; i++) {
            assertThat(order(buyer, "penuh-" + i, 28_000, null, item(EGG, 1)).status()).isEqualTo(201);
        }
        assertThat(order(buyer, "penuh-5", 28_000, null, item(EGG, 1)).status()).isEqualTo(409);
        assertBooksBalance();
    }

    @Test
    @DisplayName("Voucher yang penukarannya sedang dibatalkan tidak bisa dipakai, dan yang sudah dipakai tidak bisa dibatalkan")
    void reversedCouponCannotBeUsed() throws Exception {
        String coupon = coupon(10_000, 50_000);
        UUID redemption = redemptionJournal(coupon);
        CountDownLatch reversed = new CountDownLatch(1);
        CountDownLatch commit = new CountDownLatch(1);
        CompletableFuture<Void> reversal = CompletableFuture.runAsync(() -> transaction.executeWithoutResult(tx -> {
            ledger.reverseTransaction(redemption, "salah tukar");
            reversed.countDown();
            await(commit);
        }));
        await(reversed);
        CompletableFuture<Reply> order = CompletableFuture.supplyAsync(
                () -> order(buyer, "balapan", RICE_PRICE - 10_000, coupon, item(RICE, 1)));
        Thread.sleep(500);
        assertThat(order).isNotDone();
        commit.countDown();
        reversal.get();
        assertThat(order.get().status()).isEqualTo(404);

        String used = coupon(10_000, 50_000);
        assertThat(order(buyer, "pakai", RICE_PRICE - 10_000, used, item(RICE, 1)).status()).isEqualTo(201);
        Reply refused = send("admin", "ADMIN", "POST", "/ledger/transactions/" + redemptionJournal(used) + "/reverse",
                "{\"reason\":\"salah tukar\"}", null);
        assertThat(refused.status()).isEqualTo(400);
        assertBooksBalance();
    }

    @ParameterizedTest(name = "poin diberikan setelah {0} pengembalian")
    @ValueSource(ints = {0, 1, 2})
    @DisplayName("Paket, voucher, dan poin dalam satu pesanan: pengembalian bertahap kembali tepat ke nol")
    void refundsAddUp(int rewardAfter) throws Exception {
        String coupon = coupon(10_000, 50_000);
        long pointsBefore = balance(buyer, "A_POIN");
        LocalDateTime start = LocalDateTime.now().minusMinutes(1);
        long total = 2 * BUNDLE_PRICE + 3 * RICE_PRICE - 10_000;
        String id = order(buyer, "lengkap", total, coupon, item(BUNDLE, 2), item(RICE, 3)).text("id");
        Reply paid = pay(buyer, id, total - 7_001, 7_001);
        assertThat(paid.text("status")).isEqualTo("PAID");
        UUID payment = UUID.fromString(paid.text("paymentTransactionId"));
        assertThat(balance(storeOwner, "IDR") + balance(storeOwner, "A_POIN")).isEqualTo(total + 10_000);
        assertThat(balance("system-promo-" + storeOwner, "IDR")).isEqualTo(-10_000);
        assertThat(stockOf(EGG)).containsExactly(100, 2);
        reward(payment, rewardAfter, 0);

        // Sebelum diserahkan: satu paket dan satu beras batal, stoknya langsung bisa dijual lagi.
        Reply first = refund(id, "r1", refundItem(BUNDLE, 1), refundItem(RICE, 1));
        assertThat(first.status()).isEqualTo(201);
        assertThat(refund(id, "r1", refundItem(BUNDLE, 1), refundItem(RICE, 1)).text("id")).isEqualTo(first.text("id"));
        assertThat(refund(id, "r2", refundItem(RICE, 1)).status()).isEqualTo(409);
        List<String> approvals = race(10, 10, i -> decide(first.text("id"), "approve", "{}").text("status"));
        assertThat(approvals).containsOnly("COMPLETED");
        assertThat(stockOf(EGG)).containsExactly(100, 1);
        assertThat(stockOf(RICE)).containsExactly(100, 2);
        reward(payment, rewardAfter, 1);

        for (String next : List.of("PREPARING", "READY", "COMPLETED", "COMPLETED")) {
            assertThat(advance(id, next).text("status")).isEqualTo(next);
        }
        assertThat(stockOf(EGG)).containsExactly(99, 0);
        assertThat(stockOf(RICE)).containsExactly(98, 0);
        assertThat(refund(id, "r3", refundItem(RICE, 3)).status()).isEqualTo(400);

        // Sesudah diserahkan: telurnya kembali ke rak, berasnya rusak.
        Reply rest = refund(id, "r4", refundItem(BUNDLE, 1), refundItem(RICE, 2));
        assertThat(decide(rest.text("id"), "approve", "{\"restock\":[\"" + BUNDLE + "\"]}").text("status"))
                .isEqualTo("COMPLETED");
        assertThat(stockOf(EGG)).containsExactly(100, 0);
        assertThat(stockOf(RICE)).containsExactly(98, 0);
        reward(payment, rewardAfter, 2);

        assertThat(get(buyer, "/orders/" + id).text("status")).isEqualTo("REFUNDED");
        assertThat(balance(buyer, "IDR")).isEqualTo(1_000_000);
        assertThat(balance(buyer, "A_POIN")).isEqualTo(pointsBefore);
        assertThat(balance(storeOwner, "IDR")).isZero();
        assertThat(balance(storeOwner, "A_POIN")).isZero();
        assertThat(balance("system-promo-" + storeOwner, "IDR")).isZero();

        LocalDateTime end = LocalDateTime.now();
        Thread.sleep(20);
        var preview = settlements.preview(storeOwner, Currency.IDR, start, end, BigDecimal.ZERO);
        assertThat(preview.getGrossAmount()).isEqualByComparingTo(BigDecimal.valueOf(total - 7_001 + 10_000));
        assertThat(preview.getRefundAmount()).isEqualByComparingTo(preview.getGrossAmount());
        assertThat(preview.getRefundCount()).isEqualTo(2);

        Reply journal = get(buyer, "/ledger/transactions/" + payment);
        assertThat(journal.body().get("refundedAmount").asLong()).isEqualTo(total);
        assertThat(journal.text("reversedById")).isNotBlank();
        assertBooksBalance();
    }

    @Test
    @DisplayName("Pengantaran: stok keluar saat dibawa kurir, dan pengembalian menunggu barang diterima")
    void deliveryLeavesTheShelfWithTheCourier() {
        Reply noAddress = send(buyer, "CUSTOMER", "POST", "/orders", orderBody(28_000, null, "DELIVERY", "", item(EGG, 1)), "x");
        assertThat(noAddress.status()).isEqualTo(400);
        String id = send(buyer, "CUSTOMER", "POST", "/orders",
                orderBody(28_000, null, "DELIVERY", "Jl. Otista 1", item(EGG, 1)), "y").text("id");
        assertThat(advance(id, "PREPARING").status()).isEqualTo(404); // belum dibayar, belum terlihat toko
        pay(buyer, id, 28_000, 0);
        assertThat(advance(id, "READY").status()).isEqualTo(409);
        advance(id, "PREPARING");
        assertThat(advance(id, "READY").text("nextStatus")).isEqualTo("OUT_FOR_DELIVERY");
        assertThat(stockOf(EGG)).containsExactly(100, 1);
        advance(id, "OUT_FOR_DELIVERY");
        assertThat(stockOf(EGG)).containsExactly(99, 0);
        assertThat(refund(id, "z", refundItem(EGG, 1)).status()).isEqualTo(409);
        assertThat(advance(id, "COMPLETED").text("status")).isEqualTo("COMPLETED");

        String refundId = refund(id, "z", refundItem(EGG, 1)).text("id");
        Reply rejected = decide(refundId, "reject", "{\"note\":\"Kemasan masih utuh\"}");
        assertThat(rejected.text("status")).isEqualTo("REJECTED");
        assertThat(decide(refundId, "approve", "{}").status()).isEqualTo(409);
        assertThat(refund(id, "z2", refundItem(EGG, 1)).status()).isEqualTo(201);
        assertThat(count("SELECT count(*) FROM outbox_events WHERE topic = 'order-events' AND event_key = ?", id))
                .isEqualTo(2);
        assertBooksBalance();
    }

    @Test
    @DisplayName("Permintaan yang salah ditolak tanpa menahan stok, dan pesanan orang lain tidak terlihat")
    void refusesBadRequestsAndStrangers() {
        Reply changed = order(buyer, "h1", 1, null, item(RICE, 1));
        assertThat(changed.status()).isEqualTo(409);
        assertThat(changed.text("errorCode")).isEqualTo("PRICE_CHANGED");
        assertThat(changed.text("detail")).contains("Rp72.000");
        assertThat(order(buyer, "h2", 2 * RICE_PRICE, null, item(RICE, 1), item(RICE, 1)).status()).isEqualTo(400);
        assertThat(order(buyer, "h3", 0, null, item(RICE, 0)).status()).isEqualTo(400);
        assertThat(order(buyer, "h4", 1, null, item("tidak-ada", 1)).status()).isEqualTo(409);
        assertThat(order(buyer, "h5", 1, UUID.randomUUID().toString(), item(RICE, 1)).status()).isEqualTo(404);
        // Barang kedua habis: barang pertama tidak ikut tertahan.
        assertThat(order(buyer, "h6", 28_000 + 21_000, null, item(EGG, 1), item("kopi-kapal-api", 1)).text("errorCode"))
                .isEqualTo("STOCK_INSUFFICIENT");
        assertThat(stockOf(EGG)).containsExactly(100, 0);
        UUID dc = TestStores.registerDc(jdbc);
        assertThat(send(buyer, "CUSTOMER", "POST", "/orders", orderBody(RICE_PRICE, null, "PICKUP", null, item(RICE, 1))
                .replace(store.toString(), dc.toString()), "h7").status()).isEqualTo(400);

        String poor = "miskin-" + UUID.randomUUID();
        fund(poor, 10, 0);
        String unpaid = order(poor, "h8", RICE_PRICE, null, item(RICE, 1)).text("id");
        assertThat(pay(poor, unpaid, RICE_PRICE, 0).status()).isIn(400, 409, 422);
        assertThat(get(poor, "/orders/" + unpaid).text("status")).isEqualTo("PENDING_PAYMENT");
        assertThat(pay(poor, unpaid, 5, 5).status()).isEqualTo(400);
        assertThat(pay(poor, unpaid, -5, RICE_PRICE + 5).status()).isEqualTo(400);

        assertThat(get(buyer, "/orders/" + unpaid).status()).isEqualTo(404);
        assertThat(pay(buyer, unpaid, RICE_PRICE, 0).status()).isEqualTo(404);
        assertThat(post(buyer, "/orders/" + unpaid + "/cancel", "").status()).isEqualTo(404);
        assertThat(send("admin", "ADMIN", "GET", "/orders/" + unpaid, null, null).status()).isEqualTo(200);
        assertThat(send("admin", "ADMIN", "GET", "/refunds?status=NGAWUR", null, null).status()).isEqualTo(400);

        String mine = order(buyer, "h9", RICE_PRICE, null, item(RICE, 1)).text("id");
        pay(buyer, mine, RICE_PRICE, 0);
        String staff = "petugas-" + UUID.randomUUID().toString().substring(0, 8);
        assign(staff, store);
        assertThat(send(staff, "STORE_STAFF", "GET", "/store-orders?locationId=" + store, null, null).body()
                .get("content")).hasSize(1);
        String stranger = "petugas-" + UUID.randomUUID().toString().substring(0, 8);
        assign(stranger, TestStores.register(jdbc, "store-" + UUID.randomUUID()));
        assertThat(send(stranger, "STORE_STAFF", "GET", "/store-orders?locationId=" + store, null, null).status())
                .isEqualTo(404);
        assertThat(send(stranger, "STORE_STAFF", "POST", "/store-orders/" + mine + "/status",
                "{\"status\":\"PREPARING\"}", null).status()).isEqualTo(404);
        assertThat(send("admin", "ADMIN", "POST", "/ledger/transactions/"
                + get(buyer, "/orders/" + mine).text("paymentTransactionId") + "/reverse", "{\"reason\":\"uji\"}", null)
                .status()).isEqualTo(400);
        assertBooksBalance();
    }

    // ---- alat bantu

    /** Stok sama dengan riwayat dan reservasinya; saldo setiap akun sama dengan jumlah jurnalnya. */
    private void assertBooksBalance() {
        Reply stock = send("admin", "ADMIN", "POST", "/stock/reconciliation", "", null);
        assertThat(stock.text("status")).as(stock.body().toString()).isEqualTo("BALANCED");
        assertThat(reconciliation.run("uji", null).getStatus()).hasToString("BALANCED");
    }

    private void reward(UUID payment, int rewardAfter, int refundsSoFar) {
        if (rewardAfter == refundsSoFar) {
            ledger.awardPoints(payment);
        }
    }

    private String coupon(long discount, long minSpend) {
        String code = "UJI-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        Reply voucher = send("admin", "ADMIN", "POST", "/vouchers", """
                {"code":"%s","name":"Potongan uji","pointsCost":100,"totalQuota":5,"discountAmount":%d,"minSpend":%d,
                 "startsAt":"2020-01-01T00:00:00","endsAt":"2099-01-01T00:00:00"}""".formatted(code, discount, minSpend),
                code);
        assertThat(voucher.status()).as(String.valueOf(voucher.body())).isEqualTo(201);
        send("admin", "ADMIN", "PATCH", "/vouchers/" + voucher.text("id") + "/status", "{\"status\":\"ACTIVE\"}", null);
        Reply redeemed = send(buyer, "CUSTOMER", "POST", "/vouchers/" + voucher.text("id") + "/redeem",
                "{\"ownerId\":\"" + buyer + "\"}", code);
        assertThat(redeemed.status()).as(String.valueOf(redeemed.body())).isBetween(200, 201);
        return get(buyer, "/vouchers/mine").body().get(0).get("id").asString();
    }

    private UUID redemptionJournal(String coupon) {
        return jdbc.queryForObject("SELECT transaction_id FROM voucher_redemptions WHERE id = ?::uuid", UUID.class, coupon);
    }

    private void fund(String owner, long idr, long points) {
        jdbc.update("""
                INSERT INTO accounts (owner_id, account_name, account_type, currency, balance, opening_balance)
                VALUES (?, 'uji', 'LIABILITY', 'IDR', ?, ?), (?, 'uji', 'LIABILITY', 'A_POIN', ?, ?)
                """, owner, idr, idr, owner, points, points);
    }

    private void stock(String sku, int quantity) {
        Reply opened = send("pusat", "PROCUREMENT", "POST", "/stock/opening",
                "{\"locationId\":\"%s\",\"items\":[{\"sku\":\"%s\",\"quantity\":%d}]}".formatted(store, sku, quantity), null);
        assertThat(opened.status()).isEqualTo(201);
    }

    private void assign(String username, UUID location) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO app_users (id, username, password_hash, version) VALUES (?, ?, 'x', 0)", id, username);
        jdbc.update("INSERT INTO app_user_roles (user_id, role) VALUES (?, 'STORE_STAFF')", id);
        jdbc.update("INSERT INTO user_role_locations VALUES (?, 'STORE_STAFF', ?)", id, location);
    }

    private long balance(String owner, String currency) {
        return jdbc.queryForObject("SELECT coalesce(sum(balance), 0) FROM accounts WHERE owner_id = ? AND currency::text = ?",
                BigDecimal.class, owner, currency).longValueExact();
    }

    private List<Integer> stockOf(String sku) {
        return jdbc.queryForObject("SELECT on_hand, reserved FROM stock_balances WHERE location_id = ? AND sku = ?",
                (rs, n) -> List.of(rs.getInt(1), rs.getInt(2)), store, sku);
    }

    private long count(String sql, Object argument) {
        return jdbc.queryForObject(sql, Long.class, argument);
    }

    private static String item(String sku, int quantity) {
        return "{\"sku\":\"" + sku + "\",\"quantity\":" + quantity + "}";
    }

    private static String refundItem(String sku, int quantity) {
        return item(sku, quantity);
    }

    private String orderBody(long expected, String coupon, String fulfillment, String address, String... items) {
        return """
                {"locationId":"%s","fulfillment":"%s","deliveryAddress":%s,"voucherRedemptionId":%s,
                 "expectedTotal":%d,"items":[%s]}""".formatted(store, fulfillment,
                address == null ? "null" : '"' + address + '"', coupon == null ? "null" : '"' + coupon + '"',
                expected, String.join(",", items));
    }

    private Reply order(String user, String key, long expected, String coupon, String... items) {
        return send(user, "CUSTOMER", "POST", "/orders", orderBody(expected, coupon, "PICKUP", null, items), key);
    }

    private Reply pay(String user, String id, long idr, long points) {
        return post(user, "/orders/" + id + "/pay", "{\"idr\":" + idr + ",\"points\":" + points + "}");
    }

    private Reply refund(String orderId, String key, String... items) {
        return send(buyer, "CUSTOMER", "POST", "/orders/" + orderId + "/refunds",
                "{\"reason\":\"rusak\",\"items\":[" + String.join(",", items) + "]}", key);
    }

    private Reply decide(String refundId, String decision, String body) {
        return send("admin", "ADMIN", "POST", "/refunds/" + refundId + "/" + decision, body, null);
    }

    private Reply advance(String orderId, String status) {
        return send("admin", "ADMIN", "POST", "/store-orders/" + orderId + "/status", "{\"status\":\"" + status + "\"}", null);
    }

    private Reply get(String user, String path) {
        return send(user, "CUSTOMER", "GET", path, null, null);
    }

    private Reply post(String user, String path, String body) {
        return send(user, "CUSTOMER", "POST", path, body, null);
    }

    private Reply send(String user, String role, String method, String path, String body, String key) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1" + path))
                .header("Authorization", "Bearer " + jwt.generateToken(user, List.of(role)))
                .header("Content-Type", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body));
        if (key != null) {
            request.header("X-Idempotency-Key", key);
        }
        try {
            HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
            return new Reply(response.statusCode(), json.readTree(response.body().isEmpty() ? "{}" : response.body()));
        } catch (java.io.IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        } catch (InterruptedException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private interface Task {
        String run(int index) throws Exception;
    }

    private static List<String> race(int count, int threads, Task task) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            List<Future<String>> futures = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                int index = i;
                futures.add(pool.submit(() -> {
                    start.await();
                    return task.run(index);
                }));
            }
            start.countDown();
            List<String> results = new ArrayList<>();
            for (Future<String> future : futures) {
                results.add(future.get());
            }
            return results;
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
