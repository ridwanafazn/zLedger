package com.kiosq.zledger.procurement;

import java.util.UUID;

/** Isi ulang barang ini sampai {@code target} bila stoknya tinggal {@code min} atau kurang. */
public record ReorderRuleResponse(UUID locationId, String sku, String name, int min, int target, UUID sourceDcId,
                                  UUID supplierId, String sourceName) {
}
