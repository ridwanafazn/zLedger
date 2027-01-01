package com.kiosq.zledger.asset;

import com.kiosq.zledger.asset.AssetResponse.Status;
import com.kiosq.zledger.domain.enums.UserRole;
import com.kiosq.zledger.dto.PageResponse;
import com.kiosq.zledger.infrastructure.Documents;
import com.kiosq.zledger.infrastructure.security.LocationAccess;
import com.kiosq.zledger.infrastructure.security.WalletAccess;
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
import java.util.UUID;

/**
 * Tabung LPG dan galon bernomor seri. Petugas bekerja di lokasinya; pengadaan mendaftarkan dan mempensiunkan di mana saja.
 */
@RestController
@RequestMapping("/api/v1/assets")
@RequiredArgsConstructor
@Tag(name = "Tabung dan galon", description = "Penukaran, perpindahan, isi ulang, dan riwayat per nomor seri")
class AssetController {

    private static final UserRole[] STAFF = {UserRole.STORE_STAFF, UserRole.DC_STAFF};

    private final AssetService assets;
    private final LocationAccess locationAccess;

    @GetMapping
    @Operation(summary = "Tabung di satu lokasi", description = "q mencocokkan awal nomor seri.")
    ResponseEntity<PageResponse<AssetResponse>> search(
            @RequestParam UUID locationId,
            @RequestParam(required = false) Status status,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            Authentication authentication) {
        locationAccess.requireOrProcurement(authentication, locationId, STAFF);
        return ResponseEntity.ok(assets.search(locationId, status, q, page, size));
    }

    @GetMapping("/summary")
    @Operation(summary = "Jumlah tabung per jenis dan status di satu lokasi")
    ResponseEntity<List<AssetSummary>> summary(@RequestParam UUID locationId, Authentication authentication) {
        locationAccess.requireOrProcurement(authentication, locationId, STAFF);
        return ResponseEntity.ok(assets.summary(locationId));
    }

    @GetMapping("/{serial}")
    @Operation(summary = "Satu tabung beserta 100 kejadian terakhir",
            description = "Petugas hanya bisa membuka tabung di lokasinya atau yang dipegang pelanggan.")
    ResponseEntity<AssetResponse> get(@PathVariable String serial, Authentication authentication) {
        AssetResponse asset = assets.get(serial);
        if (asset.locationId() != null && !WalletAccess.isProcurement(authentication)
                && !locationAccess.canAccess(authentication, asset.locationId(), STAFF)) {
            throw new EntityNotFoundException("Nomor seri " + serial + " tidak ada di lokasi Anda");
        }
        return ResponseEntity.ok(asset);
    }

    @PostMapping
    @Operation(summary = "Daftarkan tabung", description = "409 bila ada nomor seri yang sudah terdaftar.")
    ResponseEntity<List<AssetResponse>> register(@Valid @RequestBody AssetRequest.Register request,
                                                 Authentication authentication) {
        locationAccess.requireOrProcurement(authentication, request.locationId(), STAFF);
        return ResponseEntity.status(HttpStatus.CREATED).body(assets.register(request, authentication.getName()));
    }

    @PostMapping("/swaps")
    @Operation(summary = "Serahkan tabung isi, terima tabung kosong",
            description = "Keduanya tercatat atau tidak sama sekali. Kunci yang sama tidak menukar dua kali.")
    ResponseEntity<AssetResponse> swap(@RequestHeader("X-Idempotency-Key") String key,
                                       @Valid @RequestBody AssetRequest.Swap request, Authentication authentication) {
        locationAccess.require(authentication, request.locationId(), UserRole.STORE_STAFF);
        return ResponseEntity.ok(assets.swap(request, authentication.getName(), Documents.requireKey(key)));
    }

    @PostMapping("/returns")
    @Operation(summary = "Terima tabung kosong tanpa penukaran")
    ResponseEntity<AssetResponse> takeIn(@Valid @RequestBody AssetRequest.TakeIn request, Authentication authentication) {
        locationAccess.require(authentication, request.locationId(), UserRole.STORE_STAFF);
        return ResponseEntity.ok(assets.takeIn(request, authentication.getName()));
    }

    @PostMapping("/refills")
    @Operation(summary = "Tandai tabung kosong sudah terisi")
    ResponseEntity<List<AssetResponse>> refill(@Valid @RequestBody AssetRequest.Batch request,
                                               Authentication authentication) {
        locationAccess.require(authentication, request.locationId(), STAFF);
        return ResponseEntity.ok(assets.refill(request, authentication.getName()));
    }

    @PostMapping("/moves")
    @Operation(summary = "Pindahkan tabung ke lokasi lain", description = "Dicatat petugas lokasi asal.")
    ResponseEntity<List<AssetResponse>> move(@Valid @RequestBody AssetRequest.Move request,
                                             Authentication authentication) {
        locationAccess.require(authentication, request.fromId(), STAFF);
        return ResponseEntity.ok(assets.move(request, authentication.getName()));
    }

    @PostMapping("/retirements")
    @Operation(summary = "Pensiunkan tabung", description = "PROCUREMENT atau ADMIN. Tidak bisa dibatalkan.")
    ResponseEntity<AssetResponse> retire(@Valid @RequestBody AssetRequest.Retire request, Authentication authentication) {
        return ResponseEntity.ok(assets.retire(request, authentication.getName()));
    }
}
