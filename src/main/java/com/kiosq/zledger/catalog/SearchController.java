package com.kiosq.zledger.catalog;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Hanya ada bila Elasticsearch dipasang. */
@RestController
@ConditionalOnProperty(name = "app.search.enabled", havingValue = "true")
@RequestMapping("/api/v1/admin/search")
@RequiredArgsConstructor
@Tag(name = "Admin", description = "Pengawasan sistem, khusus ADMIN")
class SearchController {

    private final ProductSearch search;

    record Rebuilt(int products) {
    }

    @PostMapping("/rebuild")
    @Operation(summary = "Bangun ulang indeks pencarian",
            description = "ADMIN. Pencarian tetap berjalan dengan indeks lama sampai yang baru siap.")
    ResponseEntity<Rebuilt> rebuild() {
        return ResponseEntity.ok(new Rebuilt(search.rebuild()));
    }
}
