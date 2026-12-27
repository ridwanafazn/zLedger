package com.alfagift.finledger.controller;

import com.alfagift.finledger.domain.enums.Currency;
import com.alfagift.finledger.domain.enums.ReferenceType;
import com.alfagift.finledger.dto.CheckoutRequest;
import com.alfagift.finledger.dto.CheckoutRequest.TenderDetail;
import com.alfagift.finledger.dto.CheckoutResponse;
import com.alfagift.finledger.dto.MutationResponse;
import com.alfagift.finledger.dto.PageResponse;
import com.alfagift.finledger.dto.ReversalResponse;
import com.alfagift.finledger.dto.TransactionDetailResponse;
import com.alfagift.finledger.dto.TransactionSummaryResponse;
import com.alfagift.finledger.infrastructure.InsufficientBalanceException;
import com.alfagift.finledger.infrastructure.IdempotencyRejectedException;
import com.alfagift.finledger.infrastructure.exception.GlobalExceptionHandler;
import com.alfagift.finledger.service.LedgerService;
import jakarta.persistence.EntityNotFoundException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Unit test untuk {@link LedgerController}.
 * <p>
 * Memverifikasi:
 * <ul>
 *   <li>Endpoint /checkout mengembalikan 200 dan respons yang betul</li>
 *   <li>Endpoint /redeem mengembalikan 200</li>
 *   <li>Endpoint /accounts/{id}/mutations mengembalikan daftar mutasi</li>
 *   <li>Penanganan InsufficientBalanceException → 400</li>
 *   <li>Penanganan IdempotencyRejectedException → 409</li>
 *   <li>Validasi request gagal → 400</li>
 * </ul>
 */
@ExtendWith(MockitoExtension.class)
class LedgerControllerTest {

    private MockMvc mockMvc;
    private ObjectMapper objectMapper = new ObjectMapper();

    @Mock
    private LedgerService ledgerService;

    @Mock
    private com.alfagift.finledger.service.AccountService accountService;

    @InjectMocks
    private LedgerController ledgerController;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(ledgerController)
                .setControllerAdvice(new GlobalExceptionHandler())
                .defaultRequest(get("/").principal(user("admin", "ADMIN")))
                .build();
    }

    private static TestingAuthenticationToken user(String username, String role) {
        return new TestingAuthenticationToken(username, null, "ROLE_" + role);
    }

    @Test
    @DisplayName("POST /checkout harus mengembalikan 200 dan CheckoutResponse")
    void checkout_shouldReturn200AndResponse() throws Exception {
        // Given
        CheckoutResponse response = CheckoutResponse.builder()
                .transactionId(UUID.randomUUID())
                .ownerId("cust-001")
                .merchantId("merch-001")
                .currency(Currency.IDR)
                .totalAmount(new BigDecimal("50000.00"))
                .balanceRemaining(new BigDecimal("50000.00"))
                .status("SUCCESS")
                .build();

        CheckoutRequest request = CheckoutRequest.builder()
                .ownerId("cust-001")
                .merchantId("merch-001")
                .totalAmount(new BigDecimal("50000.00"))
                .currency(Currency.IDR)
                .idempotencyKey("idem-001")
                .tenders(List.of(TenderDetail.builder()
                        .currency(Currency.IDR)
                        .amount(new BigDecimal("50000.00"))
                        .description("Pembelian")
                        .build()))
                .build();

        when(ledgerService.processMultiTenderPayment(any(CheckoutRequest.class))).thenReturn(response);

        // When & Then
        mockMvc.perform(post("/api/v1/ledger/checkout")
                        .header("X-Idempotency-Key", "idem-001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"))
                .andExpect(jsonPath("$.totalAmount").value(50000.00))
                .andExpect(jsonPath("$.currency").value("IDR"))
                .andExpect(jsonPath("$.transactionId").exists());
    }

    @Test
    @DisplayName("POST /redeem harus mengembalikan 200")
    void redeem_shouldReturn200() throws Exception {
        // Given
        CheckoutResponse response = CheckoutResponse.builder()
                .transactionId(UUID.randomUUID())
                .ownerId("cust-001")
                .merchantId("system")
                .currency(Currency.A_POIN)
                .totalAmount(new BigDecimal("10000.00"))
                .balanceRemaining(new BigDecimal("90000.00"))
                .status("SUCCESS")
                .build();

        when(ledgerService.redeemFlashSale(anyString(), any(java.util.UUID.class), any(Integer.class), anyString()))
                .thenReturn(response);

        // When & Then
        mockMvc.perform(post("/api/v1/ledger/redeem")
                        .param("ownerId", "cust-001")
                        .param("voucherId", UUID.randomUUID().toString())
                        .param("points", "10000")
                        .param("idempotencyKey", "idem-redeem-001"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"))
                .andExpect(jsonPath("$.currency").value("A_POIN"));
    }

    @Test
    @DisplayName("POST /transactions/{id}/reverse harus mengembalikan status REVERSED")
    void reverseTransaction_shouldReturn200() throws Exception {
        UUID transactionId = UUID.randomUUID();
        ReversalResponse response = ReversalResponse.builder()
                .originalTransactionId(transactionId)
                .reversalTransactionId(UUID.randomUUID())
                .referenceType(ReferenceType.REFUND)
                .totalDebit(new BigDecimal("50000.00"))
                .totalCredit(new BigDecimal("50000.00"))
                .reason("uji")
                .status("REVERSED")
                .build();

        when(ledgerService.reverseTransaction(eq(transactionId), eq("uji"))).thenReturn(response);

        mockMvc.perform(post("/api/v1/ledger/transactions/{id}/reverse", transactionId)
                        .header("X-Idempotency-Key", "rev-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"uji\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REVERSED"))
                .andExpect(jsonPath("$.referenceType").value("REFUND"));
    }

    @Test
    @DisplayName("Reversal ganda harus 400")
    void reverseTransaction_twice_shouldReturn400() throws Exception {
        UUID transactionId = UUID.randomUUID();
        when(ledgerService.reverseTransaction(eq(transactionId), any()))
                .thenThrow(new IllegalArgumentException("Transaksi sudah pernah dibalik"));

        mockMvc.perform(post("/api/v1/ledger/transactions/{id}/reverse", transactionId)
                        .header("X-Idempotency-Key", "rev-2")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"dobel\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_REQUEST"));
    }

    @Test
    @DisplayName("GET /accounts/{id}/mutations harus mengembalikan daftar mutasi")
    void getMutations_shouldReturnListOfLedgerEntries() throws Exception {
        // Given
        UUID accountId = UUID.randomUUID();
        com.alfagift.finledger.domain.entities.LedgerEntry entry =
                com.alfagift.finledger.domain.entities.LedgerEntry.builder()
                        .id(UUID.randomUUID())
                        .amount(new BigDecimal("50000.00"))
                        .build();

        when(accountService.getAccount(accountId)).thenReturn(ownedBy("cust-001"));
        when(ledgerService.getAccountMutations(accountId, 0, 20)).thenReturn(
                PageResponse.<MutationResponse>builder()
                        .content(List.of(MutationResponse.builder()
                                .id(UUID.randomUUID())
                                .accountId(accountId)
                                .amount(new BigDecimal("50000.00"))
                                .build()))
                        .page(PageResponse.PageMetadata.builder()
                                .number(0).size(20).totalElements(1).totalPages(1)
                                .first(true).last(true).numberOfElements(1)
                                .build())
                        .sort(List.of())
                        .build());

        // When & Then
        mockMvc.perform(get("/api/v1/ledger/accounts/{accountId}/mutations", accountId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].amount").value(50000.00));
    }

    @Test
    @DisplayName("POST /checkout dengan balance tidak mencukupi harus mengembalikan 400")
    void checkout_insufficientBalance_shouldReturn400() throws Exception {
        // Given
        CheckoutRequest request = CheckoutRequest.builder()
                .ownerId("cust-001")
                .merchantId("merch-001")
                .totalAmount(new BigDecimal("50000.00"))
                .currency(Currency.IDR)
                .idempotencyKey("idem-001")
                .tenders(List.of(TenderDetail.builder()
                        .currency(Currency.IDR)
                        .amount(new BigDecimal("50000.00"))
                        .description("Pembelian")
                        .build()))
                .build();

        when(ledgerService.processMultiTenderPayment(any(CheckoutRequest.class)))
                .thenThrow(new InsufficientBalanceException("Balans tidak mencukupi"));

        // When & Then
        mockMvc.perform(post("/api/v1/ledger/checkout")
                        .header("X-Idempotency-Key", "idem-001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("BALANCE_INSUFFICIENT"));
    }

    @Test
    @DisplayName("POST /checkout dengan duplicate idempotency key harus mengembalikan 409")
    void checkout_duplicateIdempotency_shouldReturn409() throws Exception {
        // Given
        CheckoutRequest request = CheckoutRequest.builder()
                .ownerId("cust-001")
                .merchantId("merch-001")
                .totalAmount(new BigDecimal("50000.00"))
                .currency(Currency.IDR)
                .idempotencyKey("idem-duplicate")
                .tenders(List.of(TenderDetail.builder()
                        .currency(Currency.IDR)
                        .amount(new BigDecimal("50000.00"))
                        .description("Pembelian")
                        .build()))
                .build();

        when(ledgerService.processMultiTenderPayment(any(CheckoutRequest.class)))
                .thenThrow(new IdempotencyRejectedException("Permintaan duplikat"));

        // When & Then
        mockMvc.perform(post("/api/v1/ledger/checkout")
                        .header("X-Idempotency-Key", "idem-duplicate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_REJECTED"));
    }

    @Test
    @DisplayName("POST /checkout dengan request body invalid harus mengembalikan 400")
    void checkout_invalidRequest_shouldReturn400() throws Exception {
        // Given - missing required fields
        String invalidJson = "{}";

        // When & Then
        mockMvc.perform(post("/api/v1/ledger/checkout")
                        .header("X-Idempotency-Key", "idem-001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(invalidJson))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));
    }

    /* ------------------------------------------------------------------ */
    /* Sprint C: endpoint transaksi                                        */
    /* ------------------------------------------------------------------ */

    private static com.alfagift.finledger.dto.AccountResponse ownedBy(String ownerId) {
        return com.alfagift.finledger.dto.AccountResponse.builder().ownerId(ownerId).build();
    }

    @Test
    @DisplayName("Checkout dan redeem memakai dompet orang lain harus 403 tanpa menyentuh service")
    void spendingFromForeignWallet_shouldReturn403() throws Exception {
        mockMvc.perform(post("/api/v1/ledger/checkout").principal(user("budi", "CUSTOMER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"ownerId":"korban","merchantId":"merch-001","totalAmount":1000,"currency":"IDR",
                                 "idempotencyKey":"k-1","tenders":[{"currency":"IDR","amount":1000}]}
                                """))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("FORBIDDEN"));

        mockMvc.perform(post("/api/v1/ledger/redeem").principal(user("budi", "MERCHANT"))
                        .param("ownerId", "korban")
                        .param("voucherId", UUID.randomUUID().toString())
                        .param("points", "100")
                        .param("idempotencyKey", "k-2"))
                .andExpect(status().isForbidden());

        org.mockito.Mockito.verifyNoInteractions(ledgerService);
    }

    @Test
    @DisplayName("Mutasi dan detail transaksi milik orang lain harus 403; daftar dibatasi ke pemilik")
    void readingForeignLedger_shouldBeScopedToOwner() throws Exception {
        UUID id = UUID.randomUUID();
        when(accountService.getAccount(id)).thenReturn(ownedBy("korban"));
        when(ledgerService.getTransaction(id)).thenReturn(TransactionDetailResponse.builder()
                .id(id)
                .entries(List.of(
                        TransactionDetailResponse.Entry.builder().ownerId("korban").build(),
                        TransactionDetailResponse.Entry.builder().ownerId("merch-001").build()))
                .build());

        mockMvc.perform(get("/api/v1/ledger/accounts/{id}/mutations", id).principal(user("budi", "CUSTOMER")))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/ledger/transactions/{id}", id).principal(user("budi", "CUSTOMER")))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/ledger/transactions/{id}", id).principal(user("korban", "CUSTOMER")))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/ledger/transactions").param("ownerId", "korban")
                        .principal(user("budi", "CUSTOMER")))
                .andExpect(status().isOk());
        org.mockito.Mockito.verify(ledgerService).listTransactions(0, 20, null, null, null, null, "budi");

        mockMvc.perform(get("/api/v1/ledger/transactions").param("ownerId", " korban ")
                        .principal(user("admin", "ADMIN")))
                .andExpect(status().isOk());
        org.mockito.Mockito.verify(ledgerService).listTransactions(0, 20, null, null, null, null, "korban");
    }

    @Test
    @DisplayName("GET /transactions harus mengembalikan halaman transaksi")
    void listTransactions_shouldReturnPage() throws Exception {
        PageResponse<TransactionSummaryResponse> page = PageResponse.<TransactionSummaryResponse>builder()
                .content(List.of(TransactionSummaryResponse.builder()
                        .id(UUID.randomUUID())
                        .idempotencyKey("idem-001")
                        .referenceType(ReferenceType.PAYMENT)
                        .entryCount(2)
                        .totalAmount(new BigDecimal("50000.00"))
                        .build()))
                .page(PageResponse.PageMetadata.builder()
                        .number(0).size(20).totalElements(1).totalPages(1)
                        .first(true).last(true).numberOfElements(1)
                        .build())
                .sort(List.of(PageResponse.SortInfo.builder()
                        .field("createdAt").direction("DESC").build()))
                .build();

        when(ledgerService.listTransactions(0, 20, null, null, null, null, null)).thenReturn(page);

        mockMvc.perform(get("/api/v1/ledger/transactions"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].entryCount").value(2))
                .andExpect(jsonPath("$.content[0].referenceType").value("PAYMENT"));
    }

    @Test
    @DisplayName("GET /transactions?referenceType=PAYMENT harus meneruskan filter")
    void listTransactions_shouldForwardReferenceTypeFilter() throws Exception {
        PageResponse<TransactionSummaryResponse> empty = PageResponse.<TransactionSummaryResponse>builder()
                .content(List.of())
                .page(PageResponse.PageMetadata.builder()
                        .number(0).size(20).totalElements(0).totalPages(0)
                        .first(true).last(true).numberOfElements(0)
                        .build())
                .sort(List.of())
                .build();

        when(ledgerService.listTransactions(0, 20, "PAYMENT", null, null, null, null)).thenReturn(empty);

        mockMvc.perform(get("/api/v1/ledger/transactions").param("referenceType", "PAYMENT"))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("GET /transactions/{id} harus mengembalikan detail dengan status balanced")
    void getTransaction_shouldReturnDetail() throws Exception {
        UUID transactionId = UUID.randomUUID();

        TransactionDetailResponse detail = TransactionDetailResponse.builder()
                .id(transactionId)
                .idempotencyKey("idem-001")
                .referenceType(ReferenceType.PAYMENT)
                .totalDebit(new BigDecimal("50000.00"))
                .totalCredit(new BigDecimal("50000.00"))
                .balanced(true)
                .entries(List.of())
                .build();

        when(ledgerService.getTransaction(transactionId)).thenReturn(detail);

        mockMvc.perform(get("/api/v1/ledger/transactions/{id}", transactionId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balanced").value(true))
                .andExpect(jsonPath("$.totalDebit").value(50000.00));
    }

    @Test
    @DisplayName("GET /transactions/{id} tidak ditemukan harus 404 problem+json")
    void getTransaction_notFound_shouldReturn404() throws Exception {        UUID transactionId = UUID.randomUUID();

        when(ledgerService.getTransaction(transactionId))
                .thenThrow(new EntityNotFoundException("Transaksi tidak ditemukan: " + transactionId));

        mockMvc.perform(get("/api/v1/ledger/transactions/{id}", transactionId))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("NOT_FOUND"))
                .andExpect(jsonPath("$.type").exists())
                .andExpect(jsonPath("$.instance").exists());
    }

    @Test
    @DisplayName("POST /redeem tanpa idempotency key harus 400")
    void redeem_withoutIdempotencyKey_shouldReturn400() throws Exception {
        mockMvc.perform(post("/api/v1/ledger/redeem")
                        .param("ownerId", "cust-001")
                        .param("voucherId", UUID.randomUUID().toString())
                        .param("points", "1000"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_REQUEST"));
    }

    @Test
    @DisplayName("POST /checkout duplikat idempotency harus 409, bukan 500")
    void checkout_duplicateIdempotencyConstraint_shouldReturn409() throws Exception {
        CheckoutRequest request = CheckoutRequest.builder()
                .ownerId("cust-001")
                .merchantId("merch-001")
                .totalAmount(new BigDecimal("1000.00"))
                .currency(Currency.IDR)
                .idempotencyKey("idem-dup")
                .tenders(List.of(TenderDetail.builder()
                        .currency(Currency.IDR)
                        .amount(new BigDecimal("1000.00"))
                        .description("dup")
                        .build()))
                .build();

        when(ledgerService.processMultiTenderPayment(any(CheckoutRequest.class)))
                .thenThrow(new org.springframework.dao.DataIntegrityViolationException("unique violation"));

        mockMvc.perform(post("/api/v1/ledger/checkout")
                        .header("X-Idempotency-Key", "idem-dup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("CONFLICT"));
    }

    @Test
    @DisplayName("Redeem dengan kunci milik sistem ditolak agar tidak menghalangi jurnal poin")
    void redeem_reservedKey_shouldBeRejected() throws Exception {
        mockMvc.perform(post("/api/v1/ledger/redeem")
                        .header("X-Idempotency-Key", "REWARD-" + UUID.randomUUID())
                        .param("ownerId", "cust-001")
                        .param("voucherId", UUID.randomUUID().toString())
                        .param("points", "1"))
                .andExpect(status().isBadRequest());
    }
}
