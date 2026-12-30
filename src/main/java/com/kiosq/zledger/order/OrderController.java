package com.kiosq.zledger.order;

import com.kiosq.zledger.dto.PageResponse;
import com.kiosq.zledger.infrastructure.security.WalletAccess;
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
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Pesanan pembeli. Pemiliknya selalu dari token.
 */
@RestController
@RequestMapping("/api/v1/orders")
@RequiredArgsConstructor
@Tag(name = "Pesanan", description = "Memesan, membayar, membatalkan, dan mengajukan pengembalian")
class OrderController {

    private final OrderService orders;
    private final RefundService refunds;

    @PostMapping
    @Operation(summary = "Buat pesanan",
            description = "Harga dihitung server dan stok ditahan 15 menit. 409 PRICE_CHANGED bila totalnya berbeda dari "
                    + "expectedTotal, 409 STOCK_INSUFFICIENT bila stok kurang. Kunci yang sama menjawab pesanan yang sama.")
    ResponseEntity<OrderResponse> create(@RequestHeader("X-Idempotency-Key") String key,
                                         @Valid @RequestBody OrderRequest request, Authentication authentication) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(orders.create(authentication.getName(), requireKey(key), request));
    }

    @GetMapping
    @Operation(summary = "Pesanan saya", description = "Terbaru lebih dulu.")
    ResponseEntity<PageResponse<OrderResponse>> list(
            @RequestParam(required = false) List<OrderStatus> status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            Authentication authentication) {
        return ResponseEntity.ok(orders.mine(authentication.getName(), statuses(status), page, size));
    }

    @GetMapping("/{id}")
    @Operation(summary = "Detail pesanan", description = "Pesanan orang lain dijawab 404. ADMIN bisa melihat semua.")
    ResponseEntity<OrderResponse> get(@PathVariable UUID id, Authentication authentication) {
        return ResponseEntity.ok(orders.get(id, WalletAccess.isAdmin(authentication) ? null : authentication.getName()));
    }

    @PostMapping("/{id}/pay")
    @Operation(summary = "Bayar pesanan",
            description = "Dompet didebit dan stok dikunci dalam satu transaksi. Aman dikirim ulang: pesanan hanya "
                    + "dibayar sekali. 409 ORDER_EXPIRED bila batas waktunya lewat.")
    ResponseEntity<OrderResponse> pay(@PathVariable UUID id, @Valid @RequestBody PayRequest request,
                                      Authentication authentication) {
        return ResponseEntity.ok(orders.pay(id, authentication.getName(), request));
    }

    @PostMapping("/{id}/cancel")
    @Operation(summary = "Batalkan pesanan yang belum dibayar", description = "Stok dan voucher-nya dilepas.")
    ResponseEntity<OrderResponse> cancel(@PathVariable UUID id, Authentication authentication) {
        return ResponseEntity.ok(orders.cancel(id, authentication.getName()));
    }

    @PostMapping("/{id}/refunds")
    @Operation(summary = "Ajukan pengembalian barang",
            description = "Sebagian atau semua barang. Uang kembali setelah disetujui admin.")
    ResponseEntity<RefundResponse> refund(@PathVariable UUID id, @RequestHeader("X-Idempotency-Key") String key,
                                          @Valid @RequestBody RefundRequest request, Authentication authentication) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(refunds.request(id, authentication.getName(), requireKey(key), request));
    }

    static Set<OrderStatus> statuses(List<OrderStatus> status) {
        return status == null ? Set.of() : Set.copyOf(status);
    }

    private static String requireKey(String key) {
        if (key.isBlank() || key.length() > 128) {
            throw new IllegalArgumentException("X-Idempotency-Key harus 1 sampai 128 karakter");
        }
        return key;
    }
}
