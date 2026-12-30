package com.kiosq.zledger.inventory;

import com.kiosq.zledger.domain.enums.UserRole;
import com.kiosq.zledger.dto.PageResponse;
import com.kiosq.zledger.infrastructure.security.LocationAccess;
import com.kiosq.zledger.infrastructure.security.WalletAccess;
import com.kiosq.zledger.inventory.StockCountResponse.Status;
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

import java.util.UUID;

/**
 * Petugas menghitung di lokasinya; pengadaan atau admin yang menyetujui.
 */
@RestController
@RequestMapping("/api/v1/stock-counts")
@RequiredArgsConstructor
@Tag(name = "Opname", description = "Hitung fisik dan persetujuan selisih")
class StockCountController {

    private static final UserRole[] STAFF = {UserRole.STORE_STAFF, UserRole.DC_STAFF};

    private final StockCountService counts;
    private final LocationAccess locationAccess;

    @GetMapping
    @Operation(summary = "Daftar opname", description = "Petugas wajib mengisi locationId; pengadaan dan admin boleh semua.")
    ResponseEntity<PageResponse<StockCountResponse>> search(
            @RequestParam(required = false) UUID locationId,
            @RequestParam(required = false) Status status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            Authentication authentication) {
        if (locationId == null && !WalletAccess.isProcurement(authentication)) {
            throw new IllegalArgumentException("locationId wajib diisi");
        }
        locationAccess.requireOrProcurement(authentication, locationId, STAFF);
        return ResponseEntity.ok(counts.search(locationId, status, page, size));
    }

    @GetMapping("/{id}")
    @Operation(summary = "Detail opname", description = "Stok tercatat disembunyikan selama masih dihitung.")
    ResponseEntity<StockCountResponse> get(@PathVariable UUID id, Authentication authentication) {
        locationAccess.requireOrProcurement(authentication, counts.locationOf(id), STAFF);
        return ResponseEntity.ok(counts.get(id));
    }

    @PostMapping
    @Operation(summary = "Mulai opname", description = "409 bila lokasi ini masih punya opname yang belum selesai.")
    ResponseEntity<StockCountResponse> open(@Valid @RequestBody StockCountRequest.Open request,
                                            Authentication authentication) {
        locationAccess.require(authentication, request.locationId(), STAFF);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(counts.open(request.locationId(), authentication.getName()));
    }

    @PostMapping("/{id}/items")
    @Operation(summary = "Catat hitungan satu barang", description = "Barang yang sama boleh dihitung ulang.")
    ResponseEntity<StockCountResponse> record(@PathVariable UUID id, @Valid @RequestBody StockCountRequest.Line line,
                                              Authentication authentication) {
        requireStaff(authentication, id);
        return ResponseEntity.ok(counts.record(id, line, authentication.getName()));
    }

    @PostMapping("/{id}/submit")
    @Operation(summary = "Serahkan hitungan", description = "Tanpa selisih, opname langsung selesai.")
    ResponseEntity<StockCountResponse> submit(@PathVariable UUID id, Authentication authentication) {
        requireStaff(authentication, id);
        return ResponseEntity.ok(counts.submit(id, authentication.getName()));
    }

    @PostMapping("/{id}/cancel")
    @Operation(summary = "Batalkan opname yang belum diserahkan")
    ResponseEntity<StockCountResponse> cancel(@PathVariable UUID id, Authentication authentication) {
        requireStaff(authentication, id);
        return ResponseEntity.ok(counts.cancel(id, authentication.getName()));
    }

    @PostMapping("/{id}/approve")
    @Operation(summary = "Setujui selisih", description = "PROCUREMENT atau ADMIN yang tidak ikut menghitung. Stok disesuaikan sebesar selisihnya.")
    ResponseEntity<StockCountResponse> approve(@PathVariable UUID id, @Valid @RequestBody StockCountRequest.Decision decision,
                                               Authentication authentication) {
        return ResponseEntity.ok(counts.approve(id, decision.note(), authentication.getName()));
    }

    @PostMapping("/{id}/reject")
    @Operation(summary = "Tolak hitungan", description = "Alasan wajib. Stok tidak berubah; petugas memulai opname baru.")
    ResponseEntity<StockCountResponse> reject(@PathVariable UUID id, @Valid @RequestBody StockCountRequest.Decision decision,
                                              Authentication authentication) {
        return ResponseEntity.ok(counts.reject(id, decision.note(), authentication.getName()));
    }

    private void requireStaff(Authentication authentication, UUID id) {
        locationAccess.require(authentication, counts.locationOf(id), STAFF);
    }
}
