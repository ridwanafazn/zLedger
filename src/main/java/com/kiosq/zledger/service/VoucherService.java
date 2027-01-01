package com.kiosq.zledger.service;

import com.kiosq.zledger.domain.enums.VoucherStatus;
import com.kiosq.zledger.dto.PageResponse;
import com.kiosq.zledger.dto.VoucherCreateRequest;
import com.kiosq.zledger.dto.VoucherRedemptionResponse;
import com.kiosq.zledger.dto.VoucherResponse;

import java.util.UUID;

/**
 * Use case katalog voucher dan redeem flash sale.
 */
public interface VoucherService {

    VoucherResponse create(VoucherCreateRequest request);

    VoucherResponse get(UUID voucherId);

    PageResponse<VoucherResponse> search(String status, Boolean activeOnly, int page, int size);

    VoucherResponse updateStatus(UUID voucherId, VoucherStatus status);

    /**
     * Redeem voucher secara atomik: kuota dikurangi di bawah pessimistic lock,
     * poin dipotong lewat jurnal ledger double-entry.
     *
     * @param voucherId ID voucher
     * @param ownerId   pemilik akun poin
     * @return detail redeem
     */
    VoucherRedemptionResponse redeem(UUID voucherId, String ownerId);
}
