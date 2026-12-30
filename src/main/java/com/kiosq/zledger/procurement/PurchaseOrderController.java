package com.kiosq.zledger.procurement;

import com.kiosq.zledger.domain.enums.UserRole;
import com.kiosq.zledger.dto.PageResponse;
import com.kiosq.zledger.infrastructure.Documents;
import com.kiosq.zledger.infrastructure.security.LocationAccess;
import com.kiosq.zledger.infrastructure.security.WalletAccess;
import com.kiosq.zledger.procurement.PurchaseOrderResponse.Status;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Pengadaan pusat membuat pesanan; petugas DC menerima barangnya tanpa melihat harga beli.
 */
@RestController
@RequestMapping("/api/v1/purchase-orders")
@RequiredArgsConstructor
@Tag(name = "Pembelian", description = "Pesanan ke supplier dan penerimaan barang di pusat distribusi")
class PurchaseOrderController {

    private final PurchaseOrderService orders;
    private final LocationAccess locationAccess;

    @GetMapping
    @Operation(summary = "Daftar pesanan pembelian", description = "Petugas DC wajib mengisi dcId. Terbaru lebih dulu.")
    ResponseEntity<PageResponse<PurchaseOrderResponse>> search(
            @RequestParam(required = false) UUID dcId,
            @RequestParam(required = false) List<Status> status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            Authentication authentication) {
        boolean central = WalletAccess.isProcurement(authentication);
        if (dcId == null && !central) {
            throw new IllegalArgumentException("dcId wajib diisi");
        }
        locationAccess.requireOrProcurement(authentication, dcId, UserRole.DC_STAFF);
        PageResponse<PurchaseOrderResponse> found =
                orders.search(dcId, status == null ? Set.of() : Set.copyOf(status), page, size);
        if (!central) {
            found.setContent(found.getContent().stream().map(PurchaseOrderResponse::withoutCosts).toList());
        }
        return ResponseEntity.ok(found);
    }

    @GetMapping("/{id}")
    @Operation(summary = "Detail pesanan pembelian beserta penerimaannya")
    ResponseEntity<PurchaseOrderResponse> get(@PathVariable UUID id, Authentication authentication) {
        locationAccess.requireOrProcurement(authentication, orders.dcOf(id), UserRole.DC_STAFF);
        return ResponseEntity.ok(visible(orders.get(id), authentication));
    }

    @PostMapping
    @Operation(summary = "Buat draf pesanan", description = "Harga beli boleh 0 selama masih draf.")
    ResponseEntity<PurchaseOrderResponse> create(@RequestHeader("X-Idempotency-Key") String key,
                                                 @Valid @RequestBody PurchaseOrderRequest.Create request,
                                                 Authentication authentication) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(orders.create(request, authentication.getName(), Documents.requireKey(key)));
    }

    @PutMapping("/{id}")
    @Operation(summary = "Ganti isi draf")
    ResponseEntity<PurchaseOrderResponse> update(@PathVariable UUID id,
                                                 @Valid @RequestBody PurchaseOrderRequest.Update request) {
        return ResponseEntity.ok(orders.update(id, request));
    }

    @PostMapping("/{id}/place")
    @Operation(summary = "Tandai sudah dipesan ke supplier", description = "Semua harga beli harus terisi.")
    ResponseEntity<PurchaseOrderResponse> place(@PathVariable UUID id) {
        return ResponseEntity.ok(orders.place(id));
    }

    @PostMapping("/{id}/cancel")
    @Operation(summary = "Batalkan", description = "Hanya bila belum ada barang yang diterima.")
    ResponseEntity<PurchaseOrderResponse> cancel(@PathVariable UUID id) {
        return ResponseEntity.ok(orders.cancel(id));
    }

    @PostMapping("/{id}/close")
    @Operation(summary = "Tutup dengan sisa yang tidak akan dikirim")
    ResponseEntity<PurchaseOrderResponse> close(@PathVariable UUID id) {
        return ResponseEntity.ok(orders.close(id));
    }

    @PostMapping("/{id}/receipts")
    @Operation(summary = "Terima barang",
            description = "DC_STAFF di DC-nya atau ADMIN. Boleh bertahap; satu baris satu batch. 409 bila melebihi "
                    + "sisa pesanan, atau batch-nya ditarik atau kedaluwarsa. Kunci yang sama tidak menambah stok lagi.")
    ResponseEntity<PurchaseOrderResponse> receive(@PathVariable UUID id,
                                                  @RequestHeader("X-Idempotency-Key") String key,
                                                  @Valid @RequestBody PurchaseOrderRequest.Receipt request,
                                                  Authentication authentication) {
        locationAccess.require(authentication, orders.dcOf(id), UserRole.DC_STAFF);
        return ResponseEntity.status(HttpStatus.CREATED).body(visible(
                orders.receive(id, request, authentication.getName(), Documents.requireKey(key)), authentication));
    }

    private static PurchaseOrderResponse visible(PurchaseOrderResponse order, Authentication authentication) {
        return WalletAccess.isProcurement(authentication) ? order : order.withoutCosts();
    }
}
