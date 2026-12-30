package com.kiosq.zledger.procurement;

import com.kiosq.zledger.infrastructure.security.JwtService;
import com.kiosq.zledger.support.TestApi;
import com.kiosq.zledger.support.TestApi.Reply;
import com.kiosq.zledger.support.TestRedis;
import com.kiosq.zledger.support.TestStores;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;

import org.springframework.http.HttpMethod;
import org.springframework.kafka.test.context.EmbeddedKafka;

import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Rantai pasok lewat HTTP: supplier, pembelian, penerimaan, pengiriman ke toko, dan usulan isi ulang lewat Kafka.
 */
@Testcontainers
@EmbeddedKafka(partitions = 1, bootstrapServersProperty = "spring.kafka.bootstrap-servers")
@SpringBootTest(properties = {"app.outbox.poll-interval-ms=200", "app.replenishment.check-interval-ms=3600000",
        "app.stock.quarantine-interval-ms=3600000"})
@AutoConfigureMockMvc
class ProcurementIntegrationTest {

    private static final String MILK = "susu-ultra-1l";
    private static final String RICE = "beras-pandan-5kg";

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:16-alpine");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        TestRedis.register(registry);
    }

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private ReplenishmentService replenishment;
    private TestApi api;
    private UUID dc;
    private UUID store;
    private String gudang;
    private String kasir;
    private String supplier;
    private String lot;

    @Autowired
    void api(MockMvc mvc, JwtService jwt, ObjectMapper json, JdbcTemplate jdbcTemplate) {
        api = new TestApi(mvc, jwt, json, jdbcTemplate);
    }

    @BeforeEach
    void setUp() {
        dc = TestStores.registerDc(jdbc);
        store = TestStores.register(jdbc, "store-" + UUID.randomUUID());
        gudang = api.staff("DC_STAFF", dc);
        kasir = api.staff("STORE_STAFF", store);
        lot = "L" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        supplier = central("/suppliers", "{'code':'s-" + lot.toLowerCase()
                + "','name':'PT Susu Segar','leadTimeDays':3}").text("/id");
    }

    @Test
    @DisplayName("Penerimaan bertahap: kiriman kembar dihitung sekali, kelebihan ditolak, petugas DC tidak melihat harga")
    void receivesInParts() throws Exception {
        String po = order(MILK, 100, 0);
        assertThat(central("/purchase-orders/" + po + "/place", "{}").status()).as("harga belum diisi").isEqualTo(400);
        assertThat(api.send("pusat", "PROCUREMENT", HttpMethod.PUT, "/purchase-orders/" + po,
                "{'items':[{'sku':'" + MILK + "','quantity':100,'unitCost':15000}]}", null).number("/total")).isEqualTo(1_500_000);
        assertThat(receive(po, "dini", MILK, lot, 1, 0).status()).as("belum dipesan").isEqualTo(409);
        assertThat(central("/purchase-orders/" + po + "/place", "{}").text("/status")).isEqualTo("ORDERED");

        List<Object> twins = TestApi.race(8, i -> receive(po, "truk-1", MILK, lot, 60, 5).status());
        assertThat(twins).containsOnly(201);
        assertThat(onHand(dc, MILK)).isEqualTo(60);
        assertThat(receive(po, "truk-1", MILK, lot, 61, 0).status()).as("kunci sama, isi beda").isNotEqualTo(201);
        assertThat(receive(po, "truk-2", MILK, lot, 41, 0).status()).as("melebihi sisa").isEqualTo(409);
        List<Object> race = TestApi.race(8, i -> receive(po, "rebutan-" + i, MILK, lot, 20, 0).status());
        assertThat(race).filteredOn(Integer.valueOf(201)::equals).hasSize(2);
        assertThat(onHand(dc, MILK)).isEqualTo(100);

        Reply seen = api.get(gudang, "DC_STAFF", "/purchase-orders/" + po);
        assertThat(seen.text("/status")).isEqualTo("RECEIVED");
        assertThat(seen.body().at("/items/0/unitCost").isNull()).isTrue();
        assertThat(seen.body().at("/total").isNull()).isTrue();
        assertThat(seen.body().at("/receipts").size()).isEqualTo(3);
        assertThat(api.get(api.staff("DC_STAFF", TestStores.registerDc(jdbc)), "DC_STAFF", "/purchase-orders/" + po)
                .status()).isEqualTo(404);
        assertBalanced();
    }

    @Test
    @DisplayName("Pengiriman: keluar per batch, tercatat di jalan, selisih tidak masuk stok, dan aman dikirim ulang")
    void movesGoodsToTheStore() throws Exception {
        fill(MILK, lot, 30);
        String id = central("/stock-transfers", transfer(MILK, 25), "kirim-" + lot).text("/id");
        assertThat(central("/stock-transfers", transfer(MILK, 25), "kirim-" + lot).text("/id")).isEqualTo(id);
        assertThat(central("/stock-transfers", transfer(MILK, 24), "kirim-" + lot).status()).isEqualTo(409);
        String path = "/stock-transfers/" + id;
        String items = "{'items':[{'sku':'" + MILK + "','quantity':%d}]}";

        assertThat(api.post(kasir, "STORE_STAFF", path + "/receive", "{'loads':[{'lineNo':1,'received':1}]}").status()).isEqualTo(409);
        assertThat(api.post(gudang, "DC_STAFF", path + "/dispatch", items.formatted(26)).status()).isEqualTo(400);
        List<Object> sent = TestApi.race(8, i -> api.post(gudang, "DC_STAFF", path + "/dispatch", items.formatted(20)).status());
        assertThat(sent).containsOnly(200);
        assertThat(onHand(dc, MILK)).isEqualTo(10);

        String lotId = central("/lots?q=" + lot).text("/0/id");
        assertThat(central("/lots/" + lotId + "/trace").number("/moving/0/quantity")).isEqualTo(20);

        assertThat(api.post(kasir, "STORE_STAFF", path + "/receive", "{'loads':[{'lineNo':1,'received':21}]}").status()).isEqualTo(400);
        List<Object> arrived = TestApi.race(8, i ->
                api.post(kasir, "STORE_STAFF", path + "/receive", "{'loads':[{'lineNo':1,'received':18}]}").status());
        assertThat(arrived).containsOnly(200);
        assertThat(onHand(store, MILK)).isEqualTo(18);
        Reply done = api.get(kasir, "STORE_STAFF", path);
        assertThat(done.text("/loads/0/lotCode")).isEqualTo(lot);
        assertThat(done.number("/loads/0/received")).isEqualTo(18);
        assertThat(central(path + "/cancel", "{}").status()).isEqualTo(409);
        assertBalanced();
    }

    @Test
    @DisplayName("Batch ditarik selagi di jalan: begitu diterima toko langsung dikarantina, tidak pernah bisa dijual")
    void recallReachesGoodsInTransit() {
        fill(MILK, lot, 12);
        String path = "/stock-transfers/" + central("/stock-transfers", transfer(MILK, 12), "tarik-" + lot).text("/id");
        api.post(gudang, "DC_STAFF", path + "/dispatch", "{'items':[{'sku':'" + MILK + "','quantity':12}]}");
        String lotId = central("/lots?q=" + lot).text("/0/id");
        assertThat(central("/recalls", "{'lotId':'" + lotId + "','reason':'uji lab gagal'}").status()).isEqualTo(201);

        assertThat(api.post(kasir, "STORE_STAFF", path + "/receive", "{'loads':[{'lineNo':1,'received':12}]}").status()).isEqualTo(200);
        assertThat(onHand(store, MILK)).isZero();
        assertThat(central("/lots/" + lotId + "/trace").number("/places/0/quarantined")).isEqualTo(12);
        assertBalanced();
    }

    @Test
    @DisplayName("Stok turun ke batas: usulan muncul lewat Kafka, sekali terima satu pengiriman, lalu hilang")
    void suggestsRestockFromEvents() throws Exception {
        fill(RICE, lot, 50);
        rule(store, 10, 40, "'sourceDcId':'" + dc + "'");
        assertThat(open(store).number("/content/0/quantity")).as("toko masih kosong").isEqualTo(40);
        ship(RICE, 40);
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() ->
                assertThat(open(store).number("/page/totalElements")).isZero());

        central("/stock-transfers", transfer(RICE, 5), "antre-" + lot);
        sell(29);
        await().pollDelay(Duration.ofSeconds(1)).atMost(Duration.ofSeconds(20)).untilAsserted(() ->
                assertThat(open(store).number("/page/totalElements")).as("11 + 5 di jalan masih cukup").isZero());
        sell(6);
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() ->
                assertThat(open(store).number("/content/0/quantity")).isEqualTo(30));

        String id = open(store).text("/content/0/id");
        List<Object> accepted = TestApi.race(6, i -> central("/replenishment/suggestions/" + id + "/accept", "{}").status());
        assertThat(accepted).containsOnlyOnce(200).filteredOn(Integer.valueOf(409)::equals).hasSize(5);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM stock_transfers WHERE to_id = ? AND status = 'REQUESTED'",
                Integer.class, store)).isEqualTo(2);
        replenishment.evaluateAll();
        assertThat(open(store).number("/page/totalElements")).isZero();
        // DC: 10 tersisa, 35 sudah diminta toko.
        rule(dc, 5, 100, "'supplierId':'" + supplier + "'");
        assertThat(open(dc).number("/content/0/quantity")).isEqualTo(125);
        Reply po = central("/replenishment/suggestions/" + open(dc).text("/content/0/id") + "/accept", "{'quantity':130}");
        assertThat(po.text("/resultType")).isEqualTo("PURCHASE_ORDER");
        Reply draft = central("/purchase-orders/" + po.text("/resultId"));
        assertThat(draft.text("/status")).isEqualTo("DRAFT");
        assertThat(draft.number("/items/0/unitCost")).as("harga beli terakhir").isEqualTo(60_000);
        assertThat(replenishment.evaluateAll()).isZero();
    }

    @Test
    @DisplayName("Pemeriksaan berkala menemukan kekurangan walau event-nya tidak pernah datang")
    void periodicCheckCatchesMissedEvents() {
        jdbc.update("INSERT INTO reorder_rules (location_id, sku, min_quantity, target_quantity, source_dc_id, updated_by)"
                + " VALUES (?, ?, 5, 20, ?, 'uji')", store, RICE, dc);
        assertThat(replenishment.evaluateAll()).isPositive();
        assertThat(open(store).number("/content/0/quantity")).isEqualTo(20);
        String id = open(store).text("/content/0/id");
        assertThat(central("/replenishment/suggestions/" + id + "/dismiss", "{}").text("/status")).isEqualTo("DISMISSED");
        assertThat(rule(store, 5, 20, "'supplierId':'" + supplier + "'").status()).as("toko dari supplier").isEqualTo(400);
        api.send("pusat", "PROCUREMENT", HttpMethod.DELETE, "/replenishment/rules?sku=" + RICE + "&locationId=" + store, null, null);
        replenishment.evaluateAll();
        assertThat(open(store).number("/page/totalElements")).isZero();
    }

    private String order(String sku, int quantity, long cost) {
        return central("/purchase-orders", "{'supplierId':'" + supplier + "','dcId':'" + dc + "','items':[{'sku':'" + sku
                + "','quantity':" + quantity + ",'unitCost':" + cost + "}]}", UUID.randomUUID().toString()).text("/id");
    }

    private Reply receive(String po, String key, String sku, String lotCode, int accepted, int rejected) {
        return api.post(gudang, "DC_STAFF", "/purchase-orders/" + po + "/receipts", """
                {'deliveryNote':'SJ-1','lines':[{'sku':'%s','lotCode':'%s','expiresOn':'%s','accepted':%d,'rejected':%d,
                 'rejectReason':%s}]}""".formatted(sku, lotCode, LocalDate.now().plusDays(90), accepted, rejected,
                rejected > 0 ? "'penyok'" : "null"), key);
    }

    private void fill(String sku, String lotCode, int quantity) {
        String po = order(sku, quantity, 60_000);
        central("/purchase-orders/" + po + "/place", "{}");
        assertThat(receive(po, "isi", sku, lotCode, quantity, 0).text("/status")).isEqualTo("RECEIVED");
    }

    private void ship(String sku, int quantity) {
        String path = "/stock-transfers/" + central("/stock-transfers", transfer(sku, quantity), UUID.randomUUID().toString()).text("/id");
        api.post(gudang, "DC_STAFF", path + "/dispatch", "{'items':[{'sku':'" + sku + "','quantity':" + quantity + "}]}");
        assertThat(api.post(kasir, "STORE_STAFF", path + "/receive", "{'loads':[{'lineNo':1,'received':" + quantity + "}]}")
                .status()).isEqualTo(200);
    }

    /** Lewat opname, karena itu satu-satunya jalan HTTP untuk mengurangi stok toko tanpa pesanan. */
    private void sell(int quantity) {
        String path = "/stock-counts/" + api.post(kasir, "STORE_STAFF", "/stock-counts", "{'locationId':'" + store + "'}").text("/id");
        api.post(kasir, "STORE_STAFF", path + "/items", "{'sku':'" + RICE + "','counted':" + (onHand(store, RICE) - quantity) + "}");
        api.post(kasir, "STORE_STAFF", path + "/submit", "{}");
        assertThat(central(path + "/approve", "{}").status()).isEqualTo(200);
    }

    private String transfer(String sku, int quantity) {
        return "{'fromId':'" + dc + "','toId':'" + store + "','items':[{'sku':'" + sku + "','quantity':" + quantity + "}]}";
    }

    private Reply rule(UUID place, int min, int target, String source) {
        return api.send("pusat", "PROCUREMENT", HttpMethod.PUT, "/replenishment/rules", "{'locationId':'" + place
                + "','sku':'" + RICE + "','min':" + min + ",'target':" + target + "," + source + "}", null);
    }

    private Reply open(UUID place) {
        return central("/replenishment/suggestions?locationId=" + place);
    }

    private Reply central(String path) {
        return api.get("pusat", "PROCUREMENT", path);
    }

    private Reply central(String path, String body) {
        return api.post("pusat", "PROCUREMENT", path, body);
    }

    private Reply central(String path, String body, String key) {
        return api.post("pusat", "PROCUREMENT", path, body, key);
    }

    private int onHand(UUID place, String sku) {
        return jdbc.queryForObject("SELECT coalesce(sum(on_hand), 0) FROM stock_balances WHERE location_id = ? AND sku = ?",
                Integer.class, place, sku);
    }

    private void assertBalanced() {
        Reply result = api.post("admin", "ADMIN", "/stock/reconciliation", "{}");
        assertThat(result.text("/status")).as("%s", result.body()).isEqualTo("BALANCED");
    }
}
