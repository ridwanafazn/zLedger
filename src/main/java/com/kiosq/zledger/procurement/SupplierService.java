package com.kiosq.zledger.procurement;

import com.kiosq.zledger.infrastructure.Documents;
import com.kiosq.zledger.infrastructure.ResourceConflictException;
import jakarta.persistence.EntityNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

/**
 * Pemasok barang ke pusat distribusi.
 */
@Service
@RequiredArgsConstructor
class SupplierService {

    private final SupplierRepository repository;

    @Transactional(readOnly = true)
    public List<SupplierResponse> list(boolean activeOnly) {
        return repository.list(activeOnly);
    }

    @Transactional
    public SupplierResponse create(SupplierRequest.Create request) {
        return repository.insert(request, Documents.blankToNull(request.contact())).orElseThrow(() ->
                new ResourceConflictException("Kode " + request.code() + " sudah dipakai supplier lain"));
    }

    @Transactional
    public SupplierResponse update(UUID id, SupplierRequest.Update request) {
        find(id);
        return repository.update(id, request, Documents.blankToNull(request.contact())).orElseThrow(() ->
                new ResourceConflictException("Supplier ini baru saja diubah orang lain. Muat ulang lalu coba lagi"));
    }

    SupplierResponse find(UUID id) {
        SupplierResponse supplier = repository.find(List.of(id)).get(id);
        if (supplier == null) {
            throw new EntityNotFoundException("Supplier tidak ditemukan: " + id);
        }
        return supplier;
    }

    SupplierResponse requireActive(UUID id) {
        SupplierResponse supplier = find(id);
        if (!"ACTIVE".equals(supplier.status())) {
            throw new ResourceConflictException("Supplier " + supplier.name() + " sedang nonaktif");
        }
        return supplier;
    }
}
