package com.kiosq.zledger.remote;

import com.kiosq.zledger.support.TestApi;
import com.kiosq.zledger.support.TestApi.Reply;
import com.kiosq.zledger.support.TestStores;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Tiga service terpisah: alur utuh, jawaban yang hilang di jalan, dan service yang mati. Inventory di PostgreSQL;
 * {@link OracleInventoryIntegrationTest} menjalankan uji yang sama di Oracle.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SplitServicesIntegrationTest {

    private static final String RICE = "beras-pandan-5kg";
    private static final String MILK = "susu-ultra-1l";
    private static final long PRICE = 72_000;

    private SplitStack stack;
    private UUID store;
    private UUID dc;
    private String storeOwner;
    private String buyer;
    private String kasir;
    private String gudang;

    SplitStack start() {
        return new SplitStack(null);
    }

    @BeforeAll
    void startServices() {
        stack = start();
    }

    @AfterAll
    void stopServices() {
        if (stack != null) {
            stack.close();
        }
    }

    @BeforeEach
    void setUp() {
        String id = UUID.randomUUID().toString().substring(0, 8);
        storeOwner = "store-" + id;
        store = TestStores.register(stack.ledger, storeOwner);
        dc = TestStores.registerDc(stack.ledger);
        kasir = staff("STORE_STAFF", store);
        gudang = staff("DC_STAFF", dc);
        buyer = "pembeli-" + id;
        fund(buyer, 1_000_000, 20_000);
        assertThat(central("POST", "/stock/opening", "{'locationId':'" + store + "','items':[{'sku':'" + RICE
                + "','quantity':100},{'sku':'" + MILK + "','quantity':50}]}").status()).isEqualTo(201);
    }

    @AfterEach
    void heal() {
        stack.toLedger.heal();
        stack.toInventory.heal();
    }

    @Test
    @DisplayName("Data awal disalin dari database lama, dan nomor urut baru melanjutkan yang lama")
    void importsExistingData() {
        assertThat(stack.order.queryForObject("SELECT count(*) FROM products", Long.class))
                .isEqualTo(stack.ledger.queryForObject("SELECT count(*) FROM products", Long.class)).isPositive();
        assertThat(stack.inventory.queryForObject("SELECT count(*) FROM stock_movements WHERE actor = 'migrasi-v15'",
                Long.class)).isEqualTo(10);
        assertThat(stack.inventory.queryForObject("SELECT min(id) FROM stock_movements WHERE actor <> 'migrasi-v15'",
                Long.class)).isGreaterThan(stack.ledger.queryForObject("SELECT max(id) FROM stock_movements", Long.class));
    }

    @Test
    @DisplayName("Pesan dengan voucher, bayar, serahkan, dan kembalikan: tiga database sepakat")
    void ordersAcrossServices() {
        String coupon = coupon();
        String id = order("a", 2 * PRICE - 10_000, coupon, 2).text("/id");
        assertThat(pay(id, 2 * PRICE - 11_000, 1_000).text("/status")).isEqualTo("PAID");
        assertThat(stockOf(RICE)).containsExactly(100, 2);
        // Event order dan poin lewat Kafka: Rp133.000 memberi 133 poin.
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
                assertThat(balance(buyer, "A_POIN")).isEqualTo(20_000 - 100 - 1_000 + 133));

        for (String next : List.of("PREPARING", "READY", "COMPLETED")) {
            Reply moved = stack.send(kasir, "STORE_STAFF", "POST", "/store-orders/" + id + "/status",
                    "{'status':'" + next + "'}", null);
            assertThat(moved.text("/status")).as("%s", moved.body()).isEqualTo(next);
        }
        assertThat(stockOf(RICE)).containsExactly(98, 0);
        String refund = refund(id, 2).text("/id");
        assertThat(approve(refund, "{'restock':['" + RICE + "']}").text("/status")).isEqualTo("COMPLETED");
        assertThat(stockOf(RICE)).containsExactly(100, 0);
        assertThat(balance(buyer, "IDR")).isEqualTo(1_000_000);
        assertThat(balance(buyer, "A_POIN")).isEqualTo(19_900);
        assertThat(balance(storeOwner, "IDR")).isZero();
        assertBalanced();
    }

    @Test
    @DisplayName("200 pembeli berebut 50 barang lewat jaringan: tepat 50 lunas dan tidak ada yang tertahan")
    void raceAcrossServices() throws Exception {
        for (int i = 0; i < 200; i++) {
            fund(buyer + "-" + i, 20_000, 0);
        }
        List<Object> results = TestApi.race(200, i -> {
            Reply order = stack.send(buyer + "-" + i, "CUSTOMER", "POST", "/orders", body(19_800, null, MILK, 1), "r");
            return order.status() != 201 ? order.text("/errorCode") : stack.send(buyer + "-" + i, "CUSTOMER", "POST",
                    "/orders/" + order.text("/id") + "/pay", "{'idr':19800,'points':0}", null).text("/status");
        });
        assertThat(results.stream().filter("PAID"::equals)).hasSize(50);
        assertThat(results.stream().filter("STOCK_INSUFFICIENT"::equals)).hasSize(150);
        assertThat(stockOf(MILK)).containsExactly(50, 50);
        assertThat(balance(storeOwner, "IDR")).isEqualTo(50 * 19_800);
        assertBalanced();
    }

    @Test
    @DisplayName("Jawaban pembayaran hilang: pembeli melihat sedang diproses, lalu lunas dengan satu tagihan")
    void lostPaymentAnswer() {
        String id = order("a", PRICE, null, 1).text("/id");
        stack.toLedger.loseAnswersOf("/internal/ledger/payments");
        Reply paying = pay(id, PRICE, 0);
        assertThat(paying.status()).isEqualTo(200);
        assertThat(paying.text("/status")).isEqualTo("PENDING_PAYMENT");
        assertThat(paying.text("/processing")).isEqualTo("true");
        assertThat(balance(buyer, "IDR")).as("ledger sudah mendebit").isEqualTo(1_000_000 - PRICE);
        // Selama belum jelas, pesanannya tidak bisa dibatalkan.
        assertThat(cancel(id).status()).isEqualTo(409);

        stack.toLedger.heal();
        awaitSagas();
        assertThat(get(id).text("/status")).isEqualTo("PAID");
        assertThat(get(id).text("/processing")).isEqualTo("false");
        assertThat(balance(buyer, "IDR")).isEqualTo(1_000_000 - PRICE);
        assertThat(stockOf(RICE)).containsExactly(100, 1);
        assertBalanced();
    }

    @Test
    @DisplayName("Jawaban saat memesan hilang: tidak ada pesanan, stok dan voucher kembali, dan boleh dicoba lagi")
    void lostAnswersWhileOrdering() {
        String coupon = coupon();
        stack.toInventory.loseAnswersOf("/reserve");
        assertThat(order("a", PRICE - 10_000, coupon, 1).status()).isEqualTo(503);
        assertThat(stockOf(RICE)).containsExactly(100, 1);
        stack.toInventory.heal();
        awaitSagas();
        assertThat(stockOf(RICE)).containsExactly(100, 0);
        assertThat(stack.order.queryForObject("SELECT count(*) FROM orders WHERE owner_id = ?", Long.class, buyer)).isZero();

        stack.toLedger.loseAnswersOf("/claim");
        assertThat(order("a", PRICE - 10_000, coupon, 1).status()).isEqualTo(503);
        stack.toLedger.heal();
        awaitSagas();
        assertThat(order("a", PRICE - 10_000, coupon, 1).status()).as("voucher dan kunci bisa dipakai lagi").isEqualTo(201);
        assertBalanced();
    }

    @Test
    @DisplayName("Jawaban pengembalian hilang di ledger lalu di stok: uang dan barang kembali tepat sekali")
    void lostRefundAnswers() {
        String id = order("a", 3 * PRICE, null, 3).text("/id");
        pay(id, 3 * PRICE, 0);
        String first = refund(id, 1).text("/id");
        stack.toLedger.loseAnswersOf("/internal/ledger/refunds");
        assertThat(approve(first, "{}").status()).isEqualTo(503);
        stack.toLedger.heal();
        awaitSagas();
        assertThat(balance(buyer, "IDR")).isEqualTo(1_000_000 - 2 * PRICE);
        assertThat(stockOf(RICE)).containsExactly(100, 2);

        String second = refund(id, 1).text("/id");
        stack.toInventory.loseAnswersOf("/release-portions");
        assertThat(approve(second, "{}").status()).isEqualTo(503);
        stack.toInventory.heal();
        awaitSagas();
        assertThat(approve(second, "{}").text("/status")).isEqualTo("COMPLETED");
        assertThat(balance(buyer, "IDR")).isEqualTo(1_000_000 - PRICE);
        assertThat(stockOf(RICE)).containsExactly(100, 1);
        assertBalanced();
    }

    @Test
    @DisplayName("Service mati: ditolak jelas tanpa sisa, dan pembatalan tetap diterima lalu dituntaskan")
    void stoppedServices() {
        String open = order("a", PRICE, null, 1).text("/id");
        stack.toLedger.disconnect();
        assertThat(pay(open, PRICE, 0).status()).isEqualTo(503);
        assertThat(get(open).text("/processing")).as("tidak pernah terkirim, jadi boleh langsung dicoba lagi")
                .isEqualTo("false");
        stack.toLedger.heal();
        assertThat(pay(open, PRICE, 0).text("/status")).isEqualTo("PAID");

        String cancelled = order("b", PRICE, null, 1).text("/id");
        stack.toInventory.disconnect();
        assertThat(order("c", PRICE, null, 1).status()).isEqualTo(503);
        assertThat(cancel(cancelled).text("/status")).isEqualTo("CANCELLED");
        assertThat(stockOf(RICE)).containsExactly(100, 2);
        stack.toInventory.heal();
        awaitSagas();
        assertThat(stockOf(RICE)).containsExactly(100, 1);
        assertBalanced();
    }

    @Test
    @DisplayName("Saldo kurang: penolakan ledger sampai ke pembeli dan pesanannya masih bisa dibatalkan")
    void refusedPayment() {
        String poor = buyer + "-miskin";
        fund(poor, 10, 0);
        String id = stack.send(poor, "CUSTOMER", "POST", "/orders", body(PRICE, null, RICE, 1), "a").text("/id");
        Reply refused = stack.send(poor, "CUSTOMER", "POST", "/orders/" + id + "/pay", "{'idr':72000,'points':0}", null);
        assertThat(refused.text("/errorCode")).isEqualTo("BALANCE_INSUFFICIENT");
        assertThat(stack.send(poor, "CUSTOMER", "POST", "/orders/" + id + "/cancel", "", null).text("/status"))
                .isEqualTo("CANCELLED");
        assertThat(stockOf(RICE)).containsExactly(100, 0);
        assertBalanced();
    }

    @Test
    @DisplayName("Jalur antar service tertutup untuk pengguna, admin sekalipun")
    void internalApiIsClosed() {
        String path = "/internal/grants?username=" + kasir;
        assertThat(stack.internal(stack.userToken("admin", "ADMIN"), path).status()).isEqualTo(403);
        assertThat(stack.internal("ngawur", path).status()).isEqualTo(401);
        assertThat(stack.internal(stack.serviceToken(), path).status()).isEqualTo(200);
    }

    @Test
    @DisplayName("Pembelian, pengiriman, batch, opname, dan penarikan berjalan di service inventory")
    void supplyChain() throws Exception {
        String lot = "L" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        String supplier = central("POST", "/suppliers", "{'code':'s-" + lot.toLowerCase()
                + "','name':'PT Susu Segar','leadTimeDays':3}").text("/id");
        assertThat(central("PUT", "/suppliers/" + supplier, "{'name':'PT Susu','contact':'','leadTimeDays':2,"
                + "'status':'ACTIVE','version':0}").text("/name")).isEqualTo("PT Susu");
        assertThat(central("GET", "/suppliers?activeOnly=true", null).body().size()).isPositive();

        String draft = "{'supplierId':'" + supplier + "','dcId':'" + dc + "','note':'','items':[{'sku':'" + MILK
                + "','quantity':60,'unitCost':15000}]}";
        List<Object> twins = TestApi.race(6, i -> stack.send("pusat", "PROCUREMENT", "POST", "/purchase-orders", draft,
                "po-" + lot).text("/id"));
        assertThat(twins.stream().distinct()).hasSize(1);
        String po = "/purchase-orders/" + twins.getFirst();
        assertThat(central("POST", po + "/place", "{}").text("/status")).isEqualTo("ORDERED");
        String goods = "{'deliveryNote':'SJ-1','lines':[{'sku':'" + MILK + "','lotCode':'" + lot + "','expiresOn':'"
                + LocalDate.now().plusDays(90) + "','accepted':58,'rejected':2,'rejectReason':'penyok'}]}";
        List<Object> received = TestApi.race(6, i ->
                stack.send(gudang, "DC_STAFF", "POST", po + "/receipts", goods, "truk").status());
        assertThat(received).containsOnly(201);
        assertThat(onHand(dc, MILK)).isEqualTo(58);
        assertThat(central("GET", "/purchase-orders?dcId=" + dc + "&status=PARTIALLY_RECEIVED&status=RECEIVED", null)
                .number("/page/totalElements")).isEqualTo(1);
        assertThat(central("POST", po + "/close", "{}").text("/status")).isEqualTo("CLOSED");

        assertThat(central("PUT", "/replenishment/rules", "{'locationId':'" + store + "','sku':'" + MILK
                + "','min':60,'target':80,'sourceDcId':'" + dc + "'}").status()).isEqualTo(200);
        assertThat(central("PUT", "/replenishment/rules", "{'locationId':'" + store + "','sku':'" + MILK
                + "','min':60,'target':90,'sourceDcId':'" + dc + "'}").status()).isEqualTo(200);
        Reply suggestion = central("GET", "/replenishment/suggestions?locationId=" + store, null);
        assertThat(suggestion.number("/content/0/quantity")).as("%s", suggestion.body()).isEqualTo(40);
        Reply accepted = central("POST", "/replenishment/suggestions/" + suggestion.text("/content/0/id") + "/accept", "{}");
        String transfer = "/stock-transfers/" + accepted.text("/resultId");
        assertThat(stack.send(gudang, "DC_STAFF", "POST", transfer + "/dispatch",
                "{'items':[{'sku':'" + MILK + "','quantity':40}]}", null).status()).isEqualTo(200);
        String lotId = central("GET", "/lots?q=" + lot, null).text("/0/id");
        assertThat(central("GET", "/lots?q=ultra", null).body().size()).as("lewat nama barang").isPositive();
        assertThat(central("GET", "/lots/" + lotId + "/trace", null).number("/moving/0/quantity")).isEqualTo(40);
        assertThat(stack.send(kasir, "STORE_STAFF", "POST", transfer + "/receive",
                "{'loads':[{'lineNo':1,'received':40}]}", null).status()).isEqualTo(200);
        assertThat(central("GET", "/stock-transfers?toId=" + store + "&status=RECEIVED", null)
                .number("/page/totalElements")).isEqualTo(1);

        // Terjual dari stok tanpa batch dulu (50), lalu 5 dari batch ini; nomor pesanannya milik service order.
        String id = stack.send(buyer, "CUSTOMER", "POST", "/orders", body(55 * 19_800, null, MILK, 55), "besar").text("/id");
        stack.ledger.update("UPDATE accounts SET balance = 2000000, opening_balance = 2000000 WHERE owner_id = ? AND currency = 'IDR'", buyer);
        assertThat(pay(id, 55 * 19_800, 0).text("/status")).isEqualTo("PAID");
        for (String next : List.of("PREPARING", "READY", "COMPLETED")) {
            stack.send(kasir, "STORE_STAFF", "POST", "/store-orders/" + id + "/status", "{'status':'" + next + "'}", null);
        }
        Reply trace = central("GET", "/lots/" + lotId + "/trace", null);
        assertThat(trace.number("/sold")).as("%s", trace.body()).isEqualTo(5);
        assertThat(trace.text("/sales/0/orderNumber")).isEqualTo(get(id).text("/orderNumber"));

        List<Object> opened = TestApi.race(5, i -> stack.send(kasir, "STORE_STAFF", "POST", "/stock-counts",
                "{'locationId':'" + store + "'}", null).status());
        assertThat(opened).containsOnlyOnce(201);
        String count = "/stock-counts/" + central("GET", "/stock-counts?locationId=" + store + "&status=COUNTING", null)
                .text("/content/0/id");
        stack.send(kasir, "STORE_STAFF", "POST", count + "/items", "{'sku':'" + MILK + "','counted':1}", null);
        stack.send(kasir, "STORE_STAFF", "POST", count + "/items", "{'sku':'" + MILK + "','counted':33}", null);
        assertThat(stack.send(kasir, "STORE_STAFF", "POST", count + "/submit", "{}", null).text("/status")).isEqualTo("SUBMITTED");
        assertThat(central("POST", count + "/approve", "{}").text("/status")).isEqualTo("APPROVED");
        assertThat(onHand(store, MILK)).isEqualTo(33);

        assertThat(stack.send(kasir, "STORE_STAFF", "GET", "/stock/lots?locationId=" + store + "&expiringDays=100&q=ultra",
                null, null).number("/content/0/onHand")).isEqualTo(33);
        assertThat(central("POST", "/recalls", "{'lotId':'" + lotId + "','reason':'uji lab gagal'}").status()).isEqualTo(201);
        assertThat(central("GET", "/recalls", null).number("/page/totalElements")).isPositive();
        assertThat(onHand(store, MILK)).isZero();
        assertThat(stack.send(kasir, "STORE_STAFF", "POST", "/stock/quarantine/removed", "{'locationId':'" + store
                + "','lotId':'" + lotId + "','quantity':33}", null).status()).isEqualTo(204);
        assertThat(stack.send(kasir, "STORE_STAFF", "GET", "/stock/quarantine?open=false&locationId=" + store, null, null)
                .number("/page/totalElements")).isEqualTo(1);
        assertThat(stack.send(kasir, "STORE_STAFF", "GET", "/stock/quarantine?open=true&locationId=" + store, null, null)
                .number("/page/totalElements")).isZero();
        assertThat(central("GET", "/stock?low=true&q=ultra&locationId=" + store, null).number("/page/totalElements")).isEqualTo(1);
        assertThat(central("GET", "/stock/movements?sku=" + MILK + "&size=2&page=1&locationId=" + store, null)
                .body().at("/content").size()).isEqualTo(2);
        assertBalanced();
    }

    @Test
    @DisplayName("Tabung ditukar tepat sekali dan riwayatnya lengkap")
    void cylinders() throws Exception {
        String tag = "T" + UUID.randomUUID().toString().substring(0, 6).toUpperCase();
        for (String serial : List.of("-A", "-B")) {
            Reply added = stack.send(kasir, "STORE_STAFF", "POST", "/assets", "{'locationId':'" + store
                    + "','kind':'LPG_3KG','filled':true,'serials':['" + tag + serial + "']}", null);
            assertThat(added.status()).as("%s", added.body()).isEqualTo(201);
        }
        String swap = "{'locationId':'" + store + "','customer':'Bu Sri','outSerial':'" + tag + "-A','inSerial':null}";
        List<Object> swaps = TestApi.race(6, i ->
                stack.send(kasir, "STORE_STAFF", "POST", "/assets/swaps", swap, "tukar-" + tag).status());
        assertThat(swaps).containsOnly(swaps.getFirst());
        assertThat((Integer) swaps.getFirst()).isBetween(200, 201);
        String second = "{'locationId':'" + store + "','customer':'Bu Sri','outSerial':'" + tag + "-B','inSerial':'" + tag + "-A'}";
        assertThat(stack.send(kasir, "STORE_STAFF", "POST", "/assets/swaps", second, "tukar2-" + tag).status()).isBetween(200, 201);
        Reply back = stack.send(kasir, "STORE_STAFF", "GET", "/assets/" + tag + "-A", null, null);
        assertThat(back.text("/status")).isEqualTo("EMPTY");
        assertThat(back.body().at("/events").size()).isEqualTo(3);
        assertThat(stack.send(kasir, "STORE_STAFF", "GET", "/assets?locationId=" + store + "&status=EMPTY&q=" + tag, null, null)
                .number("/page/totalElements")).isEqualTo(1);
        assertThat(stack.send(kasir, "STORE_STAFF", "GET", "/assets/summary?locationId=" + store, null, null)
                .number("/0/count")).isEqualTo(1);
    }

    // ---- alat bantu

    /** Saga yang tertunda langsung dianggap waktunya, supaya uji tidak menunggu jedanya. */
    private void awaitSagas() {
        await().atMost(Duration.ofSeconds(40)).untilAsserted(() -> {
            stack.order.update("UPDATE order_sagas SET next_attempt_at = now() WHERE status = 'RUNNING' AND last_error IS NOT NULL");
            assertThat(stack.order.queryForObject("SELECT count(*) FROM order_sagas WHERE status = 'RUNNING'", Long.class))
                    .isZero();
        });
    }

    private void assertBalanced() {
        Reply stock = stack.send("admin", "ADMIN", "POST", "/stock/reconciliation", "{}", null);
        assertThat(stock.text("/status")).as("%s", stock.body()).isEqualTo("BALANCED");
        Reply books = stack.send("admin", "ADMIN", "POST", "/reconciliation/runs", "{}", null);
        assertThat(books.text("/status")).as("%s", books.body()).isEqualTo("BALANCED");
    }

    private Reply order(String key, long expected, String coupon, int quantity) {
        return stack.send(buyer, "CUSTOMER", "POST", "/orders", body(expected, coupon, RICE, quantity), key);
    }

    private String body(long expected, String coupon, String sku, int quantity) {
        return "{'locationId':'" + store + "','fulfillment':'PICKUP','voucherRedemptionId':"
                + (coupon == null ? "null" : "'" + coupon + "'") + ",'expectedTotal':" + expected
                + ",'items':[{'sku':'" + sku + "','quantity':" + quantity + "}]}";
    }

    private Reply pay(String id, long idr, long points) {
        return stack.send(buyer, "CUSTOMER", "POST", "/orders/" + id + "/pay", "{'idr':" + idr + ",'points':" + points + "}", null);
    }

    private Reply cancel(String id) {
        return stack.send(buyer, "CUSTOMER", "POST", "/orders/" + id + "/cancel", "", null);
    }

    private Reply get(String id) {
        return stack.send(buyer, "CUSTOMER", "GET", "/orders/" + id, null, null);
    }

    private Reply refund(String id, int quantity) {
        return stack.send(buyer, "CUSTOMER", "POST", "/orders/" + id + "/refunds",
                "{'reason':'rusak','items':[{'sku':'" + RICE + "','quantity':" + quantity + "}]}", UUID.randomUUID().toString());
    }

    private Reply approve(String refund, String body) {
        return stack.send("admin", "ADMIN", "POST", "/refunds/" + refund + "/approve", body, null);
    }

    private Reply central(String method, String path, String body) {
        return stack.send("pusat", "PROCUREMENT", method, path, body, "POST".equals(method) ? UUID.randomUUID().toString() : null);
    }

    private String coupon() {
        String code = "UJI-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        String voucher = stack.send("admin", "ADMIN", "POST", "/vouchers", "{'code':'" + code + "','name':'Potongan uji',"
                + "'pointsCost':100,'totalQuota':5,'discountAmount':10000,'minSpend':50000,"
                + "'startsAt':'2020-01-01T00:00:00','endsAt':'2099-01-01T00:00:00'}", code).text("/id");
        stack.send("admin", "ADMIN", "PATCH", "/vouchers/" + voucher + "/status", "{'status':'ACTIVE'}", null);
        stack.send(buyer, "CUSTOMER", "POST", "/vouchers/" + voucher + "/redeem", "{'ownerId':'" + buyer + "'}", code);
        return stack.send(buyer, "CUSTOMER", "GET", "/vouchers/mine", null, null).text("/0/id");
    }

    private void fund(String owner, long idr, long points) {
        stack.ledger.update("""
                INSERT INTO accounts (owner_id, account_name, account_type, currency, balance, opening_balance)
                VALUES (?, 'uji', 'LIABILITY', 'IDR', ?, ?), (?, 'uji', 'LIABILITY', 'A_POIN', ?, ?)
                """, owner, idr, idr, owner, points, points);
    }

    private String staff(String role, UUID location) {
        return new TestApi(null, null, null, stack.ledger).staff(role, location);
    }

    private long balance(String owner, String currency) {
        return stack.ledger.queryForObject("SELECT coalesce(sum(balance), 0) FROM accounts WHERE owner_id = ? AND currency::text = ?",
                BigDecimal.class, owner, currency).longValueExact();
    }

    private int onHand(UUID place, String sku) {
        return stack.inventory.queryForObject("SELECT coalesce(sum(on_hand), 0) FROM stock_balances WHERE location_id = ? AND sku = ?",
                Integer.class, place, sku);
    }

    private List<Integer> stockOf(String sku) {
        return stack.inventory.queryForObject("SELECT on_hand, reserved FROM stock_balances WHERE location_id = ? AND sku = ?",
                (rs, n) -> List.of(rs.getInt(1), rs.getInt(2)), store, sku);
    }
}
