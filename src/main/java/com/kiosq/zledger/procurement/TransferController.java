package com.kiosq.zledger.procurement;

import com.kiosq.zledger.domain.enums.UserRole;
import com.kiosq.zledger.dto.PageResponse;
import com.kiosq.zledger.infrastructure.Documents;
import com.kiosq.zledger.infrastructure.security.LocationAccess;
import com.kiosq.zledger.infrastructure.security.WalletAccess;
import com.kiosq.zledger.procurement.TransferResponse.Status;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.persistence.EntityNotFoundException;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * DC mengirim, toko menerima. Masing-masing hanya melihat pengiriman lokasinya.
 */
@RestController
@RequestMapping("/api/v1/stock-transfers")
@RequiredArgsConstructor
@Tag(name = "Pengiriman", description = "Barang dari pusat distribusi ke toko")
class TransferController {

    private final TransferService transfers;
    private final LocationAccess locationAccess;

    @GetMapping
    @Operation(summary = "Daftar pengiriman",
            description = "Petugas DC mengisi fromId, petugas toko mengisi toId. Terbaru lebih dulu.")
    ResponseEntity<PageResponse<TransferResponse>> search(
            @RequestParam(required = false) UUID fromId,
            @RequestParam(required = false) UUID toId,
            @RequestParam(required = false) List<Status> status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            Authentication authentication) {
        if (!WalletAccess.isProcurement(authentication)) {
            if (fromId == null && toId == null) {
                throw new IllegalArgumentException("fromId atau toId wajib diisi");
            }
            if (fromId == null || !locationAccess.canAccess(authentication, fromId, UserRole.DC_STAFF)) {
                locationAccess.require(authentication, toId == null ? fromId : toId, UserRole.STORE_STAFF);
            }
        }
        return ResponseEntity.ok(transfers.search(fromId, toId, status == null ? Set.of() : Set.copyOf(status),
                page, size));
    }

    @GetMapping("/{id}")
    @Operation(summary = "Detail pengiriman beserta muatan per batch")
    ResponseEntity<TransferResponse> get(@PathVariable UUID id, Authentication authentication) {
        TransferRepository.Transfer transfer = transfers.find(id);
        if (!WalletAccess.isProcurement(authentication)
                && !locationAccess.canAccess(authentication, transfer.fromId(), UserRole.DC_STAFF)
                && !locationAccess.canAccess(authentication, transfer.toId(), UserRole.STORE_STAFF)) {
            throw new EntityNotFoundException("Pengiriman tidak ditemukan: " + id);
        }
        return ResponseEntity.ok(transfers.get(id));
    }

    @PostMapping
    @Operation(summary = "Minta pengiriman", description = "PROCUREMENT atau ADMIN. Stok DC belum berkurang.")
    ResponseEntity<TransferResponse> create(@RequestHeader("X-Idempotency-Key") String key,
                                            @Valid @RequestBody TransferRequest.Create request,
                                            Authentication authentication) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(transfers.create(request, authentication.getName(), Documents.requireKey(key)));
    }

    @PostMapping("/{id}/dispatch")
    @Operation(summary = "Kirim", description = "DC_STAFF di DC asal atau ADMIN. Batch yang paling cepat kedaluwarsa "
            + "berangkat lebih dulu. Boleh kurang dari permintaan. Aman dikirim ulang.")
    ResponseEntity<TransferResponse> dispatch(@PathVariable UUID id, @Valid @RequestBody TransferRequest.Dispatch request,
                                              Authentication authentication) {
        locationAccess.require(authentication, transfers.find(id).fromId(), UserRole.DC_STAFF);
        return ResponseEntity.ok(transfers.dispatch(id, request, authentication.getName()));
    }

    @PostMapping("/{id}/receive")
    @Operation(summary = "Terima", description = "STORE_STAFF di toko tujuan atau ADMIN. Aman dikirim ulang.")
    ResponseEntity<TransferResponse> receive(@PathVariable UUID id, @Valid @RequestBody TransferRequest.Receive request,
                                             Authentication authentication) {
        locationAccess.require(authentication, transfers.find(id).toId(), UserRole.STORE_STAFF);
        return ResponseEntity.ok(transfers.receive(id, request, authentication.getName()));
    }

    @PostMapping("/{id}/cancel")
    @Operation(summary = "Batalkan permintaan yang belum dikirim", description = "PROCUREMENT atau ADMIN.")
    ResponseEntity<TransferResponse> cancel(@PathVariable UUID id) {
        return ResponseEntity.ok(transfers.cancel(id));
    }
}
