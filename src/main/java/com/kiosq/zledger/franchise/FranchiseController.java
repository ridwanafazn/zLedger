package com.kiosq.zledger.franchise;

import com.kiosq.zledger.domain.enums.UserRole;
import com.kiosq.zledger.dto.PageResponse;
import com.kiosq.zledger.dto.SettlementResponse;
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
 * Pemilik waralaba hanya membaca keuangan tokonya; perjanjian diatur admin.
 */
@RestController
@RequestMapping("/api/v1/franchise")
@RequiredArgsConstructor
@Tag(name = "Waralaba", description = "Perjanjian royalti, penjualan, dan pencairan per toko waralaba")
class FranchiseController {

    private final FranchiseService franchise;
    private final LocationAccess locationAccess;

    @GetMapping("/stores/{locationId}")
    @Operation(summary = "Keuangan satu toko waralaba", description = "Penjualan bulan berjalan, saldo yang belum dicairkan, dan perjanjiannya.")
    ResponseEntity<FranchiseStoreResponse> store(@PathVariable UUID locationId, Authentication authentication) {
        locationAccess.require(authentication, locationId, UserRole.FRANCHISE_OWNER);
        return ResponseEntity.ok(franchise.store(locationId));
    }

    @GetMapping("/stores/{locationId}/settlements")
    @Operation(summary = "Pencairan satu toko waralaba", description = "Terbaru lebih dulu.")
    ResponseEntity<PageResponse<SettlementResponse>> settlements(
            @PathVariable UUID locationId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            Authentication authentication) {
        locationAccess.require(authentication, locationId, UserRole.FRANCHISE_OWNER);
        return ResponseEntity.ok(franchise.settlements(locationId, page, size));
    }

    @PostMapping("/agreements")
    @Operation(summary = "Buat perjanjian", description = "ADMIN. Mengakhiri perjanjian sebelumnya pada hari yang baru mulai berlaku.")
    ResponseEntity<List<AgreementResponse>> agree(@Valid @RequestBody AgreementRequest request,
                                                  Authentication authentication) {
        return ResponseEntity.status(HttpStatus.CREATED).body(franchise.agree(request, authentication.getName()));
    }
}
