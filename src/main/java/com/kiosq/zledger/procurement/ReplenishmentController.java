package com.kiosq.zledger.procurement;

import com.kiosq.zledger.dto.PageResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * Aturan dan usulan isi ulang, khusus pengadaan pusat.
 */
@RestController
@RequestMapping("/api/v1/replenishment")
@RequiredArgsConstructor
@Tag(name = "Restock", description = "Batas minimum per barang dan usulan isi ulangnya")
class ReplenishmentController {

    private final ReplenishmentService replenishment;

    enum Status { OPEN, ACCEPTED, DISMISSED, OBSOLETE }

    @GetMapping("/suggestions")
    @Operation(summary = "Daftar usulan", description = "Usulan terbuka urut dari stok yang paling kosong.")
    ResponseEntity<PageResponse<SuggestionResponse>> suggestions(
            @RequestParam(defaultValue = "OPEN") Status status,
            @RequestParam(required = false) UUID locationId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok(replenishment.search(status.name(), locationId, page, size));
    }

    @PostMapping("/suggestions/{id}/accept")
    @Operation(summary = "Terima usulan",
            description = "Toko: membuat permintaan kirim dari DC. DC: membuat draf pesanan ke supplier dengan harga beli "
                    + "terakhir. 409 bila sudah diputuskan.")
    ResponseEntity<SuggestionResponse> accept(@PathVariable UUID id, @Valid @RequestBody ReorderRequest.Accept request,
                                              Authentication authentication) {
        return ResponseEntity.ok(replenishment.accept(id, request.quantity(), authentication.getName()));
    }

    @PostMapping("/suggestions/{id}/dismiss")
    @Operation(summary = "Abaikan usulan", description = "Muncul lagi pada perhitungan berikutnya bila stoknya masih kurang.")
    ResponseEntity<SuggestionResponse> dismiss(@PathVariable UUID id, Authentication authentication) {
        return ResponseEntity.ok(replenishment.dismiss(id, authentication.getName()));
    }

    @GetMapping("/rules")
    @Operation(summary = "Aturan isi ulang satu lokasi")
    ResponseEntity<List<ReorderRuleResponse>> rules(@RequestParam UUID locationId) {
        return ResponseEntity.ok(replenishment.rules(locationId));
    }

    @PutMapping("/rules")
    @Operation(summary = "Simpan aturan satu barang di satu lokasi", description = "Usulannya langsung dihitung.")
    ResponseEntity<List<ReorderRuleResponse>> save(@Valid @RequestBody ReorderRequest.Rule rule,
                                                   Authentication authentication) {
        return ResponseEntity.ok(replenishment.save(rule, authentication.getName()));
    }

    @DeleteMapping("/rules")
    @Operation(summary = "Hapus aturan")
    ResponseEntity<Void> delete(@RequestParam UUID locationId, @RequestParam String sku) {
        replenishment.delete(locationId, sku);
        return ResponseEntity.noContent().build();
    }
}
