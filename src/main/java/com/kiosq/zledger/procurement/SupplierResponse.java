package com.kiosq.zledger.procurement;

import java.util.UUID;

public record SupplierResponse(UUID id, String code, String name, String contact, int leadTimeDays, String status,
                               long version) {
}
