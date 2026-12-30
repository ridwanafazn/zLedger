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
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * Stok per lokasi. Petugas dan pemilik waralaba hanya melihat lokasi yang ditugaskan; pengadaan pusat semuanya.
 */
@RestController
@RequestMapping("/api/v1/stock")
@RequiredArgsConstructor
@Tag(name = "Stok", description = "Stok per lokasi, riwayat pergerakan, dan pemeriksaannya")
class StockController {

    private static final UserRole[] PLACED = {UserRole.STORE_STAFF, UserRole.DC_STAFF, UserRole.FRANCHISE_OWNER};

    private final StockService stockService;
    private final LocationAccess locationAccess;

    @GetMapping
    @Operation(summary = "Stok satu lokasi",
            description = "Urut dari yang paling sedikit. Lokasi di luar penugasan dijawab 404.")
    ResponseEntity<PageResponse<StockResponse>> list(
            @RequestParam UUID locationId,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "false") boolean low,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            Authentication authentication) {
        locationAccess.requireOrProcurement(authentication, locationId, PLACED);
        return ResponseEntity.ok(stockService.list(locationId, q, low, page, size));
    }

    @GetMapping("/movements")
    @Operation(summary = "Riwayat pergerakan satu barang di satu lokasi", description = "Terbaru lebih dulu.")
    ResponseEntity<PageResponse<StockMovementResponse>> movements(
            @RequestParam UUID locationId,
            @RequestParam String sku,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            Authentication authentication) {
        locationAccess.requireOrProcurement(authentication, locationId, PLACED);
        return ResponseEntity.ok(stockService.movements(locationId, sku, page, size));
    }

    @PostMapping("/opening")
    @Operation(summary = "Isi stok awal",
            description = "PROCUREMENT atau ADMIN. Sekali per barang per lokasi: isian yang sama aman dikirim ulang, "
                    + "jumlah berbeda dijawab 409.")
    ResponseEntity<List<StockPort.Posted>> open(@Valid @RequestBody StockOpeningRequest request,
                                                Authentication authentication) {
        return ResponseEntity.status(HttpStatus.CREATED).body(stockService.open(request, authentication.getName()));
    }

    @PostMapping("/reconciliation")
    @Operation(summary = "Cocokkan stok dengan pergerakannya",
            description = "ADMIN. Tidak mengubah data. 409 bila pemeriksaan lain sedang berjalan.")
    ResponseEntity<StockReconciliationResponse> reconcile() {
        return ResponseEntity.ok(stockService.reconcile());
    }
}
