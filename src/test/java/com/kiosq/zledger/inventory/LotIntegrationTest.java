package com.kiosq.zledger.inventory;

import com.kiosq.zledger.infrastructure.Documents;
import com.kiosq.zledger.infrastructure.ResourceConflictException;
import com.kiosq.zledger.inventory.StockPort.Movement;
import com.kiosq.zledger.inventory.StockPort.MovementType;
import com.kiosq.zledger.inventory.OrderStock.Need;
import com.kiosq.zledger.inventory.OrderStock.Portion;
import com.kiosq.zledger.inventory.StockPort.Share;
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

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Batch, kedaluwarsa, penarikan, dan opname, termasuk saat penjualan berjalan bersamaan.
 */
@Testcontainers
@SpringBootTest(properties = {"app.outbox.poll-interval-ms=3600000", "app.stock.quarantine-interval-ms=3600000",
        "app.replenishment.check-interval-ms=3600000"})
@AutoConfigureMockMvc
class LotIntegrationTest {

    private static final String MILK = "susu-ultra-1l";
    private static final String RICE = "beras-pandan-5kg";

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:16-alpine");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        TestRedis.register(registry);
        registry.add("spring.kafka.bootstrap-servers", () -> "localhost:1");
    }

    @Autowired
    private StockService stock;
    @Autowired
    private LotService lots;
    @Autowired
    private JdbcTemplate jdbc;
    private TestApi api;
    private UUID store;
    private String prefix;

    @Autowired
    void api(MockMvc mvc, JwtService jwt, ObjectMapper json, JdbcTemplate jdbcTemplate) {
        api = new TestApi(mvc, jwt, json, jdbcTemplate);
    }

    @BeforeEach
    void setUp() {
        store = TestStores.register(jdbc, "store-" + UUID.randomUUID());
        prefix = UUID.randomUUID().toString().substring(0, 6).toUpperCase() + "-";
    }

    @Test
    @DisplayName("Barang keluar: stok tanpa batch dulu, lalu yang paling cepat kedaluwarsa")
    void takesEarliestExpiryFirst() {
        move(MILK, MovementType.INITIAL, 2, null);
        UUID late = arrive(MILK, "LAMBAT", Documents.today().plusDays(60), 5);
        UUID soon = arrive(MILK, "CEPAT", Documents.today().plusDays(5), 3);
        UUID never = arrive(MILK, "AWET", null, 4);

        assertThat(move(MILK, MovementType.TRANSFER_OUT, -7, null).shares())
                .containsExactly(new Share(null, 2), new Share(soon, 3), new Share(late, 2));
        assertThat(move(MILK, MovementType.TRANSFER_OUT, -5, null).shares())
                .containsExactly(new Share(late, 3), new Share(never, 2));
        assertThat(lotStock(never)).isEqualTo(2);
        assertBalanced();
    }

    @Test
    @DisplayName("Kode batch yang sama dengan tanggal lain ditolak, begitu juga yang sudah lewat")
    void lotCodesAreConsistent() {
        LocalDate date = Documents.today().plusDays(9);
        arrive(MILK, "A", date, 1);
        assertThat(arrive(MILK, "A", date, 1)).isNotNull();
        assertThatThrownBy(() -> stock.lot(MILK, prefix + "A", date.plusDays(1)))
                .isInstanceOf(ResourceConflictException.class).hasMessageContaining("sudah tercatat");
        assertThatThrownBy(() -> stock.lot(MILK, prefix + "B", Documents.today().minusDays(1)))
                .isInstanceOf(ResourceConflictException.class).hasMessageContaining("kedaluwarsa");
    }

    @Test
    @DisplayName("Batch kedaluwarsa dipisahkan; yang sudah dipesan menyusul setelah pesanannya lepas")
    void expiredLotsLeaveTheShelf() {
        UUID old = arrive(MILK, "TUA", Documents.today(), 6);
        UUID order = reserve(MILK, 4);
        jdbc.update("UPDATE stock_lots SET expires_on = ? WHERE id = ?", Documents.today().minusDays(1), old);

        assertThat(lots.sweepBlocked()).isEqualTo(2);
        assertThat(onHand(MILK)).isEqualTo(4);
        // Tidak bisa diserahkan ke pembeli.
        assertThatThrownBy(() -> stock.fulfil(order, "uji")).isInstanceOf(ResourceConflictException.class);

        stock.release(order);
        assertThat(onHand(MILK)).isZero();
        assertThat(quarantined(old)).isEqualTo(6);
        assertThat(lots.sweepBlocked()).isZero();
        assertBalanced();
    }

    @Test
    @DisplayName("Penarikan saat 60 penjualan berjalan: setelah dijawab tidak ada satu pun yang masih keluar")
    void recallStopsConcurrentSales() throws Exception {
        UUID bad = arrive(RICE, "CACAT", null, 200);
        List<Object> results = TestApi.race(60, i -> {
            if (i == 30) {
                RecallResponse recall = lots.recall(new RecallRequest(bad, "kemasan bocor"), "pusat");
                long sold = sold(bad);
                Thread.sleep(50);
                return "ditarik:" + (sold(bad) - sold) + ":" + recall.onShelf();
            }
            move(RICE, MovementType.SALE, -1, null);
            return "terjual";
        });
        assertThat(results).contains("ditarik:0:0");
        long sold = results.stream().filter("terjual"::equals).count();
        assertThat(sold).isBetween(0L, 59L);
        assertThat(onHand(RICE)).isZero();
        assertThat(quarantined(bad)).isEqualTo(200 - (int) sold);
        assertThatThrownBy(() -> stock.lot(RICE, prefix + "CACAT", null)).isInstanceOf(ResourceConflictException.class);
        // Diulang: penarikan yang sama, bukan yang kedua.
        assertThat(lots.recall(new RecallRequest(bad, "lagi"), "pusat").reason()).isEqualTo("kemasan bocor");
        assertBalanced();
    }

    @Test
    @DisplayName("Barang yang dikembalikan pembeli masuk lagi ke batch asalnya, dan ikut ditarik bila batch-nya ditarik")
    void returnsGoBackToTheirLot() {
        UUID lot = arrive(MILK, "RETUR", Documents.today().plusDays(30), 5);
        UUID line = UUID.randomUUID();
        UUID order = UUID.randomUUID();
        stock.reserve(order, store, List.of(new Need(line, MILK, 3)));
        stock.commit(order);
        stock.fulfil(order, "uji");
        assertThat(lots.trace(lot).sold()).isEqualTo(3);
        assertThat(lots.trace(lot).sales()).singleElement()
                .satisfies(sale -> assertThat(sale.quantity()).isEqualTo(3));

        stock.takeBack(order, "retur-1-" + order, List.of(new Portion(line, 1, 3)), "uji");
        assertThat(lotStock(lot)).isEqualTo(3);
        lots.recall(new RecallRequest(lot, "salah label"), "pusat");
        stock.takeBack(order, "retur-2-" + order, List.of(new Portion(line, 1, 3)), "uji");

        assertThat(onHand(MILK)).isZero();
        assertThat(quarantined(lot)).isEqualTo(4);
        assertThat(lots.trace(lot).sold()).isEqualTo(1);
        assertBalanced();
    }

    @Test
    @DisplayName("Penjualan oleh versi lama yang tidak mengenal batch diperbaiki sendiri oleh pergerakan berikutnya")
    void healsAfterRollback() {
        UUID soon = arrive(MILK, "R1", Documents.today().plusDays(3), 4);
        UUID late = arrive(MILK, "R2", Documents.today().plusDays(30), 4);
        // Versi lama: saldo dan pergerakan, tanpa batch.
        jdbc.update("UPDATE stock_balances SET on_hand = 3 WHERE location_id = ? AND sku = ?", store, MILK);
        jdbc.update("""
                INSERT INTO stock_movements (location_id, sku, movement_type, quantity_delta, balance_after, source_type,
                                             source_id, source_line, actor)
                VALUES (?, ?, 'SALE', -5, 3, 'LAMA', ?, '1', 'lama')
                """, store, MILK, UUID.randomUUID().toString());
        assertThat(stock.reconcile().lotDiscrepancies()).isNotEmpty();

        assertThat(move(MILK, MovementType.SALE, -1, null).shares()).containsExactly(new Share(late, 1));
        assertThat(lotStock(soon)).isZero();
        assertThat(lotStock(late)).isEqualTo(2);
        assertBalanced();
    }

    @Test
    @DisplayName("Petugas mengonfirmasi rak bersih hanya untuk jumlah yang ia lihat, di lokasinya sendiri")
    void confirmsRemoval() {
        UUID lot = arrive(MILK, "KONFIRMASI", null, 5);
        String staff = api.staff("STORE_STAFF", store);
        String stranger = api.staff("STORE_STAFF", TestStores.register(jdbc, "store-" + UUID.randomUUID()));
        Reply recall = api.post("pusat", "PROCUREMENT", "/recalls", "{'lotId':'" + lot + "','reason':'bau'}");
        assertThat(recall.status()).isEqualTo(201);
        assertThat(recall.number("/cleared")).isZero();
        assertThat(recall.text("/name")).isNotEqualTo(MILK);

        String body = "{'locationId':'" + store + "','lotId':'" + lot + "','quantity':%d}";
        assertThat(api.post(stranger, "STORE_STAFF", "/stock/quarantine/removed", body.formatted(5)).status()).isEqualTo(404);
        assertThat(api.post(staff, "STORE_STAFF", "/stock/quarantine/removed", body.formatted(4)).status()).isEqualTo(409);
        assertThat(api.post(staff, "STORE_STAFF", "/stock/quarantine/removed", body.formatted(5)).status()).isEqualTo(204);
        assertThat(api.get("pusat", "PROCUREMENT", "/lots/" + lot + "/trace").text("/places/0/removed")).isEqualTo("true");
        assertThat(api.get("pusat", "PROCUREMENT", "/lots?q=" + prefix).body().size()).isEqualTo(1);
        assertThat(api.get(staff, "STORE_STAFF", "/stock/quarantine?open=true&locationId=" + store)
                .number("/page/totalElements")).isZero();
        assertThat(api.get(staff, "STORE_STAFF", "/stock/quarantine?locationId=" + store)
                .number("/page/totalElements")).isEqualTo(1);
    }

    @Test
    @DisplayName("Opname: yang diposting selisihnya, jadi penjualan setelah dihitung tidak tertimpa")
    void countsPostTheDifference() throws Exception {
        arrive(MILK, "OPN", Documents.today().plusDays(20), 20);
        arrive(RICE, "OPN", null, 10);
        String staff = api.staff("STORE_STAFF", store);
        List<Object> opened = TestApi.race(5, i -> api.post(staff, "STORE_STAFF", "/stock-counts",
                "{'locationId':'" + store + "'}").status());
        assertThat(opened).containsOnlyOnce(201).filteredOn(Integer.valueOf(409)::equals).hasSize(4);
        String id = api.get(staff, "STORE_STAFF", "/stock-counts?locationId=" + store).text("/content/0/id");
        String path = "/stock-counts/" + id;

        assertThat(api.post(staff, "STORE_STAFF", path + "/submit", "{}").status()).isEqualTo(400);
        Reply counting = api.post(staff, "STORE_STAFF", path + "/items", "{'sku':'" + MILK + "','counted':18}");
        assertThat(counting.body().at("/items/0/system").isNull()).as("stok tercatat disembunyikan").isTrue();
        api.post(staff, "STORE_STAFF", path + "/items", "{'sku':'" + RICE + "','counted':12}");
        move(MILK, MovementType.SALE, -5, null);
        Reply submitted = api.post(staff, "STORE_STAFF", path + "/submit", "{}");
        assertThat(submitted.text("/status")).isEqualTo("SUBMITTED");
        assertThat(submitted.number("/differences")).isEqualTo(2);
        assertThat(onHand(MILK)).isEqualTo(15);

        assertThat(api.post(staff, "STORE_STAFF", path + "/approve", "{}").status()).isEqualTo(403);
        assertThat(api.post(staff, "ADMIN", path + "/approve", "{}").status()).as("penghitung sendiri").isEqualTo(409);
        assertThat(api.post("pusat", "PROCUREMENT", path + "/reject", "{}").status()).isEqualTo(400);
        List<Object> approved = TestApi.race(6, i -> api.post("pusat", "PROCUREMENT", path + "/approve", "{}").status());
        assertThat(approved).containsOnlyOnce(200);
        assertThat(onHand(MILK)).isEqualTo(13);
        assertThat(onHand(RICE)).isEqualTo(12);
        assertBalanced();
    }

    @Test
    @DisplayName("Opname tanpa selisih langsung selesai, dan yang dibatalkan boleh dimulai lagi")
    void countsWithoutDifferenceFinish() {
        arrive(MILK, "PAS", null, 7);
        String staff = api.staff("STORE_STAFF", store);
        String open = "{'locationId':'" + store + "'}";
        String first = api.post(staff, "STORE_STAFF", "/stock-counts", open).text("/id");
        assertThat(api.post(staff, "STORE_STAFF", "/stock-counts/" + first + "/cancel", "{}").text("/status"))
                .isEqualTo("CANCELLED");
        String second = "/stock-counts/" + api.post(staff, "STORE_STAFF", "/stock-counts", open).text("/id");
        api.post(staff, "STORE_STAFF", second + "/items", "{'sku':'" + MILK + "','counted':9}");
        api.post(staff, "STORE_STAFF", second + "/items", "{'sku':'" + MILK + "','counted':7}");
        assertThat(api.post(staff, "STORE_STAFF", second + "/items", "{'sku':'paket-sarapan','counted':1}").status())
                .isEqualTo(400);
        assertThat(api.post(staff, "STORE_STAFF", second + "/submit", "{}").text("/status")).isEqualTo("APPROVED");
        assertThat(onHand(MILK)).isEqualTo(7);
    }

    private UUID arrive(String sku, String code, LocalDate expiresOn, int quantity) {
        UUID lot = stock.lot(sku, prefix + code, expiresOn).id();
        move(sku, MovementType.RECEIPT, quantity, lot);
        return lot;
    }

    private StockPort.Posted move(String sku, MovementType type, int delta, UUID lot) {
        return stock.post(List.of(new Movement(store, sku, type, delta, "UJI", UUID.randomUUID().toString(), sku, "uji",
                lot))).getFirst();
    }

    private UUID reserve(String sku, int quantity) {
        UUID order = UUID.randomUUID();
        stock.reserve(order, store, List.of(new Need(UUID.randomUUID(), sku, quantity)));
        return order;
    }

    private void assertBalanced() {
        StockReconciliationResponse result = stock.reconcile();
        assertThat(result.status()).as("%s", result).isEqualTo("BALANCED");
    }

    private int onHand(String sku) {
        return jdbc.queryForObject("SELECT on_hand FROM stock_balances WHERE location_id = ? AND sku = ?",
                Integer.class, store, sku);
    }

    private int lotStock(UUID lot) {
        return jdbc.queryForObject("SELECT on_hand FROM lot_balances WHERE location_id = ? AND lot_id = ?",
                Integer.class, store, lot);
    }

    private int quarantined(UUID lot) {
        return jdbc.queryForObject("SELECT coalesce(sum(quantity), 0) FROM quarantined_stock WHERE lot_id = ?",
                Integer.class, lot);
    }

    private long sold(UUID lot) {
        return jdbc.queryForObject("""
                SELECT coalesce(-sum(l.quantity), 0) FROM stock_movement_lots l JOIN stock_movements m ON m.id = l.movement_id
                 WHERE l.lot_id = ? AND m.movement_type = 'SALE'
                """, Long.class, lot);
    }
}
