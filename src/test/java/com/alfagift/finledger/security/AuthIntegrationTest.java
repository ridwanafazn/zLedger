package com.alfagift.finledger.security;

import com.alfagift.finledger.support.TestRedis;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Integration test alur user database (Fase H):
 * registrasi -> login -> me -> nonaktifkan -> token dicabut -> aktifkan kembali.
 * <p>
 * Memakai PostgreSQL dan Redis sungguhan lewat Testcontainers agar perilaku
 * security (BCrypt, RBAC, revokasi token) teruji end-to-end.
 */
@Testcontainers
@SpringBootTest
@AutoConfigureMockMvc
class AuthIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("finledger_auth")
            .withUsername("finledger")
            .withPassword("finledger_test_secret");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        TestRedis.register(registry);
        registry.add("app.registration.welcome-idr", () -> "100000");
        registry.add("app.registration.welcome-points", () -> "1000");
        // Port mati: jangan sampai tes ikut mengambil event dari Kafka development
        registry.add("spring.kafka.bootstrap-servers", () -> "localhost:1");
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    @DisplayName("Alur registrasi, login, revokasi, dan aktivasi ulang harus konsisten")
    void fullUserLifecycle() throws Exception {
        String username = "phaseh" + UUID.randomUUID().toString().substring(0, 8);
        String email = username + "@example.com";
        String password = "rahasia123";

        // 1. Registrasi publik -> 201, role CUSTOMER
        MvcResult registered = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"%s","password":"%s","email":"%s","fullName":"Phase H"}
                                """.formatted(username, password, email)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.username").value(username))
                .andExpect(jsonPath("$.roles[0]").value("CUSTOMER"))
                .andExpect(jsonPath("$.passwordHash").doesNotExist())
                .andReturn();

        String userId = read(registered).get("id").asText();

        // 2. Registrasi duplikat -> 409
        mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"%s","password":"%s"}
                                """.formatted(username, password)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("CONFLICT"));

        // 3. Login user baru -> token
        JsonNode userTokens = login(username, password);
        String userAccess = userTokens.get("accessToken").asText();
        String userRefresh = userTokens.get("refreshToken").asText();

        // 4. /me membaca profil dari database
        mockMvc.perform(get("/api/v1/auth/me")
                        .header("Authorization", "Bearer " + userAccess))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value(username))
                .andExpect(jsonPath("$.email").value(email));

        // 5. Customer tidak boleh mengakses manajemen user
        mockMvc.perform(get("/api/v1/users").header("Authorization", "Bearer " + userAccess))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("FORBIDDEN"));

        // 6. Admin menonaktifkan user
        String adminAccess = login("admin", "admin123").get("accessToken").asText();
        mockMvc.perform(patch("/api/v1/users/{id}/status", userId)
                        .header("Authorization", "Bearer " + adminAccess)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(false));

        // 7. Access token lama langsung ditolak (revokasi Redis)
        mockMvc.perform(get("/api/v1/auth/me")
                        .header("Authorization", "Bearer " + userAccess))
                .andExpect(status().isUnauthorized());

        // 8. Refresh token lama juga dicabut
        mockMvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + userRefresh + "\"}"))
                .andExpect(status().isUnauthorized());

        // 9. Login ulang ditolak karena akun nonaktif
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"%s\",\"password\":\"%s\"}".formatted(username, password)))
                .andExpect(status().isUnauthorized());

        // 10. Admin mengaktifkan kembali -> login berhasil lagi
        mockMvc.perform(patch("/api/v1/users/{id}/status", userId)
                        .header("Authorization", "Bearer " + adminAccess)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true));

        assertThat(login(username, password).get("accessToken").asText()).isNotBlank();

        // Token dari sebelum dinonaktifkan tidak hidup lagi
        me(userAccess).andExpect(status().isUnauthorized());

        // 11. Admin dapat mencari user berdasarkan role
        mockMvc.perform(get("/api/v1/users")
                        .param("role", "CUSTOMER")
                        .param("q", username)
                        .header("Authorization", "Bearer " + adminAccess))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].username").value(username));
    }

    @Test
    @DisplayName("Password sementara hanya bisa dipakai membuat password baru, dan semua sesi lama mati")
    void passwordResetAndChange() throws Exception {
        String username = "lupa" + UUID.randomUUID().toString().substring(0, 8);
        String userId = read(register(username).andExpect(status().isCreated()).andReturn()).get("id").asText();
        JsonNode old = login(username, "rahasia123");
        String admin = login("admin", "admin123").get("accessToken").asText();

        String temporary = read(resetPassword(admin, userId).andExpect(status().isOk()).andReturn())
                .get("temporaryPassword").asText();

        me(old.get("accessToken").asText()).andExpect(status().isUnauthorized());
        refresh(old.get("refreshToken").asText()).andExpect(status().isUnauthorized());
        tryLogin(username, "rahasia123").andExpect(status().isUnauthorized());
        tryLogin(username, temporary).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("PASSWORD_CHANGE_REQUIRED"))
                .andExpect(jsonPath("$.accessToken").doesNotExist());

        changePassword(username, "salah12345", "barubaru1").andExpect(status().isUnauthorized());
        changePassword(username, temporary, "pendek").andExpect(status().isBadRequest());
        changePassword(username, temporary, temporary).andExpect(status().isBadRequest());

        // Sesi baru langsung berlaku walau semua token lama baru saja dicabut
        JsonNode fresh = read(changePassword(username.toUpperCase(java.util.Locale.ROOT), temporary, "barubaru1")
                .andExpect(status().isOk()).andReturn());
        assertThat(fresh.get("username").asText()).isEqualTo(username);
        me(fresh.get("accessToken").asText()).andExpect(status().isOk());
        me(old.get("accessToken").asText()).andExpect(status().isUnauthorized());
        tryLogin(username, temporary).andExpect(status().isUnauthorized());

        // Ganti atas kemauan sendiri: perangkat lain keluar, sesi baru jalan
        JsonNode other = login(username, "barubaru1");
        JsonNode changed = read(changePassword(username, "barubaru1", "barubaru2")
                .andExpect(status().isOk()).andReturn());
        me(other.get("accessToken").asText()).andExpect(status().isUnauthorized());
        refresh(other.get("refreshToken").asText()).andExpect(status().isUnauthorized());
        me(changed.get("accessToken").asText()).andExpect(status().isOk());
        refresh(changed.get("refreshToken").asText()).andExpect(status().isOk());

        // Pelanggan tidak bisa me-reset siapa pun, dan akun nonaktif tidak bisa ganti password
        resetPassword(changed.get("accessToken").asText(), userId).andExpect(status().isForbidden());
        mockMvc.perform(patch("/api/v1/users/{id}/status", userId)
                .header("Authorization", "Bearer " + admin)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"enabled\":false}")).andExpect(status().isOk());
        changePassword(username, "barubaru2", "barubaru3").andExpect(status().isUnauthorized());
    }

    private org.springframework.test.web.servlet.ResultActions me(String token) throws Exception {
        return mockMvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + token));
    }

    private org.springframework.test.web.servlet.ResultActions refresh(String token) throws Exception {
        return mockMvc.perform(post("/api/v1/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"refreshToken\":\"" + token + "\"}"));
    }

    private org.springframework.test.web.servlet.ResultActions tryLogin(String username, String password)
            throws Exception {
        return mockMvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"%s\",\"password\":\"%s\"}".formatted(username, password)));
    }

    private org.springframework.test.web.servlet.ResultActions changePassword(
            String username, String current, String next) throws Exception {
        return mockMvc.perform(post("/api/v1/auth/change-password")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"%s\",\"currentPassword\":\"%s\",\"newPassword\":\"%s\"}"
                        .formatted(username, current, next)));
    }

    private org.springframework.test.web.servlet.ResultActions resetPassword(String token, String userId)
            throws Exception {
        return mockMvc.perform(post("/api/v1/users/{id}/password-reset", userId)
                .header("Authorization", "Bearer " + token));
    }

    @Test
    @DisplayName("Admin tidak boleh menonaktifkan akun sendiri")
    void adminCannotDisableSelf() throws Exception {
        String adminAccess = login("admin", "admin123").get("accessToken").asText();

        MvcResult me = mockMvc.perform(get("/api/v1/auth/me")
                        .header("Authorization", "Bearer " + adminAccess))
                .andExpect(status().isOk())
                .andReturn();

        String adminId = read(me).get("id").asText();

        mockMvc.perform(patch("/api/v1/users/{id}/status", adminId)
                        .header("Authorization", "Bearer " + adminAccess)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":false}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_REQUEST"));
    }

    @Test
    @DisplayName("Logout tetap bisa dipanggil tanpa access token dan mencabut refresh token")
    void logoutWithoutAccessToken_shouldRevokeRefreshToken() throws Exception {
        String username = "logout" + UUID.randomUUID().toString().substring(0, 8);
        String password = "rahasia123";

        mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"%s","password":"%s"}
                                """.formatted(username, password)))
                .andExpect(status().isCreated());

        String refreshToken = login(username, password).get("refreshToken").asText();

        mockMvc.perform(post("/api/v1/auth/logout")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + refreshToken + "\"}"))
                .andExpect(status().isNoContent());

        mockMvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + refreshToken + "\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("User hanya bisa memakai dan melihat dompetnya sendiri, dan tidak bisa mencetak poin")
    void walletOwnershipIsEnforced() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String attacker = "budi" + suffix;
        String victim = "korban" + suffix;
        String admin = login("admin", "admin123").get("accessToken").asText();
        String victimAccount = createWallet(admin, victim);

        // Username yang sudah memiliki dompet tidak bisa diklaim lewat registrasi publik
        register(victim).andExpect(status().isConflict());

        register(attacker).andExpect(status().isCreated());
        String token = login(attacker, "rahasia123").get("accessToken").asText();
        String ownAccount = wallet(token, attacker, "A_POIN").get("id").asText();

        // Redeem langsung (tanpa cek voucher) hanya untuk admin, dan poin negatif tetap ditolak
        redeem(token, victim, 100).andExpect(status().isForbidden());
        redeem(token, attacker, 100).andExpect(status().isForbidden());
        redeem(admin, attacker, -5000).andExpect(status().isBadRequest());
        redeem(admin, attacker, 100).andExpect(status().isOk());

        for (String path : new String[]{"", "/balance", "/mutations"}) {
            mockMvc.perform(get("/api/v1/ledger/accounts/" + victimAccount + path)
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isForbidden());
        }
        mockMvc.perform(get("/api/v1/ledger/accounts/" + ownAccount + "/balance")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balance").value(900.0));

        // Transaksi korban tidak muncul di daftar milik penyerang
        redeem(admin, victim, 100).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/ledger/transactions").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page.totalElements").value(1));
    }

    @Test
    @DisplayName("Akun yang mendaftar sendiri langsung bisa belanja dan ledger tetap seimbang")
    void registeredUserCanShopRightAway() throws Exception {
        String username = "baru" + UUID.randomUUID().toString().substring(0, 8);
        register(username).andExpect(status().isCreated());
        String token = login(username, "rahasia123").get("accessToken").asText();

        String key = UUID.randomUUID().toString();
        mockMvc.perform(post("/api/v1/ledger/checkout")
                        .header("Authorization", "Bearer " + token)
                        .header("X-Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"ownerId":"%s","merchantId":"toko-%s","totalAmount":30000,"currency":"IDR",
                                 "idempotencyKey":"%s","tenders":[
                                   {"currency":"IDR","amount":29000,"description":"Saldo"},
                                   {"currency":"A_POIN","amount":1000,"description":"Poin"}]}
                                """.formatted(username, username, key)))
                .andExpect(status().isOk());

        assertThat(wallet(token, username, "IDR").get("balance").asInt()).isEqualTo(71_000);
        assertThat(wallet(token, username, "A_POIN").get("balance").asInt()).isZero();

        String admin = login("admin", "admin123").get("accessToken").asText();
        mockMvc.perform(post("/api/v1/reconciliation/runs")
                        .header("Authorization", "Bearer " + admin)
                        .header("X-Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"notes\":\"registrasi\"}"))
                .andExpect(jsonPath("$.status").value("BALANCED"));
    }

    @Test
    @DisplayName("Akun demo punya dompet di database kosong, dan start berikutnya tidak menambah saldo")
    void demoUserHasWalletsAndRestartKeepsThem() throws Exception {
        String token = login("customer", "customer123").get("accessToken").asText();
        JsonNode before = wallet(token, "customer", "IDR");
        assertThat(before.get("openingBalance").asInt()).isEqualTo(100_000);

        userBootstrap.run(null);

        assertThat(wallet(token, "customer", "IDR")).isEqualTo(before);
        assertThat(wallet(token, "customer", "A_POIN").get("openingBalance").asInt()).isEqualTo(1_000);
    }

    @Autowired
    private com.alfagift.finledger.infrastructure.security.UserBootstrap userBootstrap;

    private JsonNode wallet(String token, String ownerId, String currency) throws Exception {
        return read(mockMvc.perform(get("/api/v1/ledger/accounts")
                        .param("ownerId", ownerId)
                        .param("currency", currency)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn()).get("content").get(0);
    }

    private org.springframework.test.web.servlet.ResultActions register(String username) throws Exception {
        return mockMvc.perform(post("/api/v1/auth/register")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"%s\",\"password\":\"rahasia123\"}".formatted(username)));
    }

    private org.springframework.test.web.servlet.ResultActions redeem(
            String token, String ownerId, int points) throws Exception {
        return mockMvc.perform(post("/api/v1/ledger/redeem")
                .header("Authorization", "Bearer " + token)
                .header("X-Idempotency-Key", UUID.randomUUID().toString())
                .param("ownerId", ownerId)
                .param("voucherId", UUID.randomUUID().toString())
                .param("points", String.valueOf(points)));
    }

    private String createWallet(String adminToken, String ownerId) throws Exception {
        return read(mockMvc.perform(post("/api/v1/ledger/accounts")
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"ownerId":"%s","accountName":"Dompet","accountType":"LIABILITY",
                                 "currency":"A_POIN","initialBalance":1000}
                                """.formatted(ownerId)))
                .andExpect(status().isCreated())
                .andReturn()).get("id").asText();
    }

    @Test
    @DisplayName("Refresh token hanya berlaku sekali walau dipakai bersamaan")
    void refreshTokenIsSingleUse() throws Exception {
        String refresh = login("customer", "customer123").get("refreshToken").asText();
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Callable<Integer>> calls = Collections.nCopies(8, () -> mockMvc
                    .perform(post("/api/v1/auth/refresh")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"refreshToken\":\"" + refresh + "\"}"))
                    .andReturn().getResponse().getStatus());
            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> result : pool.invokeAll(calls)) {
                statuses.add(result.get());
            }
            assertThat(statuses).containsOnly(200, 401);
            assertThat(statuses.stream().filter(status -> status == 200)).hasSize(1);
        } finally {
            pool.shutdownNow();
        }
    }

    private JsonNode login(String username, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"%s\",\"password\":\"%s\"}".formatted(username, password)))
                .andExpect(status().isOk())
                .andReturn();
        return read(result);
    }

    private JsonNode read(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }
}
