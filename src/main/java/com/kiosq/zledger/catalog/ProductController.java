package com.kiosq.zledger.catalog;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Pengelolaan produk oleh pengadaan pusat. Pembacaannya ada di {@code storefront}.
 */
@RestController
@RequestMapping("/api/v1/products")
@RequiredArgsConstructor
@Tag(name = "Produk", description = "Katalog, paket, dan ketersediaannya")
class ProductController {

    private final ProductService productService;

    @PostMapping
    @Operation(summary = "Tambah produk atau paket",
            description = "PROCUREMENT atau ADMIN. Isi paket harus barang satuan yang aktif. 409 bila SKU sudah dipakai.")
    ResponseEntity<ProductResponse> create(@Valid @RequestBody ProductCreateRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(productService.create(request));
    }

    @PatchMapping("/{sku}")
    @Operation(summary = "Ubah produk",
            description = "PROCUREMENT atau ADMIN. 409 bila versinya sudah berubah, atau bila barang masih menjadi isi "
                    + "paket yang aktif.")
    ResponseEntity<ProductResponse> update(@PathVariable String sku, @Valid @RequestBody ProductUpdateRequest request) {
        return ResponseEntity.ok(productService.update(sku, request));
    }
}
