package com.kiosq.zledger.controller;

import com.kiosq.zledger.domain.enums.LocationType;
import com.kiosq.zledger.dto.LocationCreateRequest;
import com.kiosq.zledger.dto.LocationResponse;
import com.kiosq.zledger.dto.LocationUpdateRequest;
import com.kiosq.zledger.dto.PageResponse;
import com.kiosq.zledger.infrastructure.security.WalletAccess;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import com.kiosq.zledger.service.LocationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * REST API daftar lokasi.
 */
@RestController
@RequestMapping("/api/v1/locations")
@RequiredArgsConstructor
@Tag(name = "Lokasi", description = "Toko dan pusat distribusi")
public class LocationController {

    private final LocationService locationService;

    @GetMapping
    @Operation(summary = "Daftar lokasi aktif", description = "Data umum; terbuka untuk semua yang sudah masuk.")
    public ResponseEntity<List<LocationResponse>> list(
            @RequestParam(required = false) LocationType type,
            @RequestParam(required = false) String city) {
        return ResponseEntity.ok(locationService.list(type, city));
    }

    @GetMapping("/search")
    @Operation(summary = "Cari lokasi",
            description = "q mencari di nama, kode, dan kota. Status selain ACTIVE khusus PROCUREMENT dan ADMIN.")
    public ResponseEntity<PageResponse<LocationResponse>> search(
            @RequestParam(required = false) LocationType type,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "ACTIVE") String status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            Authentication authentication) {
        String wanted = switch (status) {
            case "ACTIVE", "INACTIVE" -> status;
            case "ALL" -> null;
            default -> throw new IllegalArgumentException("status harus ACTIVE, INACTIVE, atau ALL");
        };
        if (!"ACTIVE".equals(wanted) && !WalletAccess.isProcurement(authentication)) {
            throw new AccessDeniedException("Lokasi yang ditutup hanya untuk pengadaan pusat");
        }
        return ResponseEntity.ok(locationService.search(type, wanted, q, page, size));
    }

    @GetMapping("/{id}")
    @Operation(summary = "Detail lokasi")
    public ResponseEntity<LocationResponse> get(@PathVariable UUID id, Authentication authentication) {
        return ResponseEntity.ok(locationService.get(id, WalletAccess.isProcurement(authentication)));
    }

    @PostMapping
    @Operation(summary = "Tambah toko atau pusat distribusi", description = "PROCUREMENT atau ADMIN. 409 bila kode sudah dipakai.")
    public ResponseEntity<LocationResponse> create(@Valid @RequestBody LocationCreateRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(locationService.create(request));
    }

    @PatchMapping("/{id}")
    @Operation(summary = "Ubah lokasi", description = "PROCUREMENT atau ADMIN. Lokasi INACTIVE tidak menerima pembayaran.")
    public ResponseEntity<LocationResponse> update(@PathVariable UUID id,
                                                   @Valid @RequestBody LocationUpdateRequest request) {
        return ResponseEntity.ok(locationService.update(id, request));
    }
}
