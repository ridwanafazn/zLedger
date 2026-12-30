package com.kiosq.zledger.inventory;

import java.time.LocalDate;
import java.util.UUID;

/** @param blocked ditarik atau sudah lewat tanggal kedaluwarsa */
public record LotResponse(UUID id, String lotCode, LocalDate expiresOn, String sku, String name, boolean blocked) {
}
