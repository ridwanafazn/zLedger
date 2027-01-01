package com.kiosq.zledger.order;

import com.kiosq.zledger.domain.enums.UserRole;
import com.kiosq.zledger.dto.PageResponse;
import com.kiosq.zledger.infrastructure.security.LocationAccess;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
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

import java.util.List;
import java.util.UUID;

/**
 * Antrean pesanan di toko. Petugas hanya melihat dan mengubah pesanan toko yang ditugaskan.
 */
@RestController
@RequestMapping("/api/v1/store-orders")
@RequiredArgsConstructor
@Tag(name = "Pesanan toko", description = "Menyiapkan dan menyerahkan pesanan yang sudah dibayar")
class StoreOrderController {

    private final OrderService orders;
    private final LocationAccess locationAccess;

    @GetMapping
    @Operation(summary = "Pesanan satu toko",
            description = "Yang masih dikerjakan urut dari yang paling lama menunggu. Toko di luar penugasan dijawab 404.")
    ResponseEntity<PageResponse<OrderResponse>> list(
            @RequestParam UUID locationId,
            @RequestParam(required = false) List<OrderStatus> status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            Authentication authentication) {
        locationAccess.require(authentication, locationId, UserRole.STORE_STAFF);
        return ResponseEntity.ok(orders.inStore(locationId, OrderController.statuses(status), page, size));
    }

    @PostMapping("/{id}/status")
    @Operation(summary = "Lanjutkan pesanan",
            description = "Hanya ke langkah berikutnya (nextStatus). Stok berkurang saat barang diserahkan atau diantar.")
    ResponseEntity<OrderResponse> advance(@PathVariable UUID id, @Valid @RequestBody StoreStatusRequest request,
                                          Authentication authentication) {
        if (!locationAccess.canAccess(authentication, orders.storeOf(id), UserRole.STORE_STAFF)) {
            throw OrderService.notFound(id);
        }
        return ResponseEntity.ok(orders.advance(id, request.status(), authentication.getName()));
    }
}
