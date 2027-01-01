package com.kiosq.zledger.dto;

import java.math.BigDecimal;

/** Penjualan satu toko dalam satu periode, dari ledger. */
public record SalesSummary(BigDecimal gross, BigDecimal refund, int payments, int refunds) {
}
