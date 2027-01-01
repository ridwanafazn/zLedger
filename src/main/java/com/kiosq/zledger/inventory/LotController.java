package com.kiosq.zledger.inventory;

import com.kiosq.zledger.domain.enums.UserRole;
import com.kiosq.zledger.dto.PageResponse;
import com.kiosq.zledger.infrastructure.security.LocationAccess;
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
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * Batch dan penarikan produk. Petugas hanya melihat dan mengonfirmasi lokasinya sendiri.
 */
@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
@Tag(name = "Batch dan penarikan", description = "Kedaluwarsa, pelacakan batch, karantina, dan penarikan produk")
class LotController {

    private static final UserRole[] PLACED = {UserRole.STORE_STAFF, UserRole.DC_STAFF, UserRole.FRANCHISE_OWNER};
    private static final UserRole[] STAFF = {UserRole.STORE_STAFF, UserRole.DC_STAFF};

    private final LotService lots;
    private final LocationAccess locationAccess;

    @GetMapping("/stock/lots")
    @Operation(summary = "Stok per batch di satu lokasi", description = "Yang paling cepat kedaluwarsa lebih dulu.")
    ResponseEntity<PageResponse<LotStockResponse>> stock(
            @RequestParam UUID locationId,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) Integer expiringDays,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            Authentication authentication) {
        locationAccess.requireOrProcurement(authentication, locationId, PLACED);
        return ResponseEntity.ok(lots.stock(locationId, q, expiringDays, page, size));
    }

    @GetMapping("/stock/quarantine")
    @Operation(summary = "Barang yang harus diambil dari rak", description = "Karena ditarik atau kedaluwarsa.")
    ResponseEntity<PageResponse<QuarantineResponse>> quarantined(
            @RequestParam UUID locationId,
            @RequestParam(defaultValue = "false") boolean open,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            Authentication authentication) {
        locationAccess.requireOrProcurement(authentication, locationId, PLACED);
        return ResponseEntity.ok(lots.quarantined(locationId, open, page, size));
    }

    @PostMapping("/stock/quarantine/removed")
    @Operation(summary = "Konfirmasi barang sudah diambil dari rak",
            description = "Petugas lokasi itu. 409 bila jumlahnya berubah sejak layar dibuka.")
    ResponseEntity<Void> removed(@Valid @RequestBody RemovalRequest request, Authentication authentication) {
        locationAccess.require(authentication, request.locationId(), STAFF);
        lots.confirmRemoved(request.locationId(), request.lotId(), request.quantity(), authentication.getName());
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/lots")
    @Operation(summary = "Cari batch", description = "Menurut kode batch, SKU, atau nama barang. Paling banyak 50, terbaru lebih dulu.")
    ResponseEntity<List<LotResponse>> search(@RequestParam(required = false) String q) {
        return ResponseEntity.ok(lots.search(q));
    }

    @GetMapping("/lots/{id}/trace")
    @Operation(summary = "Lacak batch", description = "Sisa per lokasi, yang di jalan, karantina, dan pesanan yang membawanya.")
    ResponseEntity<LotTraceResponse> trace(@PathVariable UUID id) {
        return ResponseEntity.ok(lots.trace(id));
    }

    @GetMapping("/recalls")
    @Operation(summary = "Daftar penarikan", description = "Terbaru lebih dulu.")
    ResponseEntity<PageResponse<RecallResponse>> recalls(@RequestParam(defaultValue = "0") int page,
                                                         @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok(lots.recalls(page, size));
    }

    @PostMapping("/recalls")
    @Operation(summary = "Tarik satu batch dari semua lokasi",
            description = "Sejak dijawab, batch ini tidak bisa dijual, dikirim, atau diserahkan. Tidak bisa dibatalkan. "
                    + "Aman dikirim ulang.")
    ResponseEntity<RecallResponse> recall(@Valid @RequestBody RecallRequest request, Authentication authentication) {
        return ResponseEntity.status(HttpStatus.CREATED).body(lots.recall(request, authentication.getName()));
    }
}
