package com.kiosq.zledger.dto;

import java.util.List;

/**
 * Hasil lomba penukaran voucher di Pusat bukti.
 */
public record VoucherRaceResponse(VoucherResponse voucher, List<Attempt> results) {

    /** @param status status HTTP yang akan diterima pelanggan untuk penukaran ini */
    public record Attempt(String ownerId, boolean ok, int status, double durationMs,
                          Integer remainingQuota, String errorCode) {
    }
}
