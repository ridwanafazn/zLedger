package com.kiosq.zledger.franchise;

import com.kiosq.zledger.dto.SalesSummary;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Keuangan satu toko waralaba.
 *
 * @param unsettled saldo toko di ledger yang belum dicairkan
 * @param sales     penjualan sejak {@code since}
 */
public record FranchiseStoreResponse(UUID locationId, String name, String city, LocalDate since, SalesSummary sales,
                                     BigDecimal unsettled, List<AgreementResponse> agreements) {
}
