package com.kiosq.zledger.infrastructure;

import java.util.List;

/**
 * Awalan kunci jurnal buatan sistem. Klien yang memakainya bisa mendahului jurnal poin atau
 * refund dan menghalangi pembuatannya.
 */
public final class ReservedIdempotencyKeys {

    private static final List<String> PREFIXES = List.of("REWARD-", "REVERSAL-", "VOUCHER-", "SETTLEMENT-PAYOUT-",
            "ORDER-");

    private ReservedIdempotencyKeys() {
    }

    public static void reject(String clientKey) {
        if (clientKey != null && PREFIXES.stream().anyMatch(clientKey::startsWith)) {
            throw new IllegalArgumentException("idempotencyKey memakai awalan yang dicadangkan sistem");
        }
    }
}
