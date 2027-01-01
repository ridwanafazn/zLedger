package com.kiosq.zledger.procurement;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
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
 * Data pemasok, khusus pengadaan pusat.
 */
@RestController
@RequestMapping("/api/v1/suppliers")
@RequiredArgsConstructor
@Tag(name = "Supplier", description = "Pemasok barang ke pusat distribusi")
class SupplierController {

    private final SupplierService suppliers;

    @GetMapping
    @Operation(summary = "Daftar supplier", description = "Urut nama.")
    ResponseEntity<List<SupplierResponse>> list(@RequestParam(defaultValue = "false") boolean activeOnly) {
        return ResponseEntity.ok(suppliers.list(activeOnly));
    }

    @PostMapping
    @Operation(summary = "Tambah supplier")
    ResponseEntity<SupplierResponse> create(@Valid @RequestBody SupplierRequest.Create request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(suppliers.create(request));
    }

    @PutMapping("/{id}")
    @Operation(summary = "Ubah supplier", description = "409 bila versinya sudah lewat.")
    ResponseEntity<SupplierResponse> update(@PathVariable UUID id, @Valid @RequestBody SupplierRequest.Update request) {
        return ResponseEntity.ok(suppliers.update(id, request));
    }
}
