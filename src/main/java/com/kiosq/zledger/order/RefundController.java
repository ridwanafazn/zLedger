package com.kiosq.zledger.order;

import com.kiosq.zledger.dto.PageResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Objects;
import java.util.UUID;

/**
 * Keputusan admin atas pengajuan pengembalian.
 */
@RestController
@RequestMapping("/api/v1/refunds")
@RequiredArgsConstructor
@Tag(name = "Pengembalian", description = "Pengajuan pengembalian barang dari pembeli (ADMIN)")
class RefundController {

    private final RefundService refunds;

    @GetMapping
    @Operation(summary = "Daftar pengajuan", description = "REQUESTED urut dari yang paling lama menunggu.")
    ResponseEntity<PageResponse<RefundResponse>> list(
            @RequestParam(required = false) @Pattern(regexp = "REQUESTED|COMPLETED|REJECTED") String status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok(refunds.list(status, page, size));
    }

    @PostMapping("/{id}/approve")
    @Operation(summary = "Setujui pengembalian",
            description = "Uang dan poin langsung kembali. restock berisi SKU yang kembali ke rak, untuk pesanan yang "
                    + "sudah diserahkan. Aman dikirim ulang.")
    ResponseEntity<RefundResponse> approve(@PathVariable UUID id,
                                           @Valid @RequestBody(required = false) RefundDecision decision,
                                           Authentication authentication) {
        return ResponseEntity.ok(refunds.approve(id, authentication.getName(),
                Objects.requireNonNullElse(decision, RefundDecision.EMPTY)));
    }

    @PostMapping("/{id}/reject")
    @Operation(summary = "Tolak pengembalian")
    ResponseEntity<RefundResponse> reject(@PathVariable UUID id,
                                          @Valid @RequestBody(required = false) RefundDecision decision,
                                          Authentication authentication) {
        return ResponseEntity.ok(refunds.reject(id, authentication.getName(),
                Objects.requireNonNullElse(decision, RefundDecision.EMPTY)));
    }
}
