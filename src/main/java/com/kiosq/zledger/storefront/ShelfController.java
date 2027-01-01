package com.kiosq.zledger.storefront;

import com.kiosq.zledger.dto.PageResponse;
import com.kiosq.zledger.infrastructure.security.WalletAccess;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Pembacaan katalog untuk belanja dan pengelolaan produk.
 */
@RestController
@RequestMapping("/api/v1/products")
@RequiredArgsConstructor
@Tag(name = "Produk", description = "Katalog, paket, dan ketersediaannya")
class ShelfController {

    private final ShelfService shelfService;

    @GetMapping
    @Operation(summary = "Cari produk",
            description = "Dengan locationId hanya barang yang dijual toko itu, lengkap dengan ketersediaannya. "
                    + "Produk berfoto tampil lebih dulu.")
    ResponseEntity<PageResponse<ShelfProduct>> browse(
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String q,
            @Parameter(description = "ACTIVE (default), INACTIVE, atau ALL. Selain ACTIVE khusus PROCUREMENT dan ADMIN")
            @RequestParam(defaultValue = "ACTIVE") String status,
            @RequestParam(required = false) UUID locationId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "24") int size,
            Authentication authentication) {
        String wanted = switch (status) {
            case "ACTIVE", "INACTIVE" -> status;
            case "ALL" -> null;
            default -> throw new IllegalArgumentException("status harus ACTIVE, INACTIVE, atau ALL");
        };
        if (!"ACTIVE".equals(wanted) && !WalletAccess.isProcurement(authentication)) {
            throw new AccessDeniedException("Produk yang dihentikan hanya untuk pengadaan pusat");
        }
        return ResponseEntity.ok(shelfService.browse(category, q, wanted, locationId, page, size));
    }

    @GetMapping("/{sku}")
    @Operation(summary = "Detail produk",
            description = "Produk yang dihentikan dijawab 404, kecuali untuk PROCUREMENT dan ADMIN.")
    ResponseEntity<ShelfProduct> get(@PathVariable String sku, @RequestParam(required = false) UUID locationId,
                                     Authentication authentication) {
        return ResponseEntity.ok(shelfService.get(sku, locationId, WalletAccess.isProcurement(authentication)));
    }

    @GetMapping("/{sku}/availability")
    @Operation(summary = "Toko yang menjual produk ini",
            description = "Status per toko, bukan jumlah persisnya. q menyaring nama, kode, atau kota.")
    ResponseEntity<PageResponse<StoreAvailability>> availability(
            @PathVariable String sku,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok(shelfService.stores(sku, q, page, size));
    }
}
