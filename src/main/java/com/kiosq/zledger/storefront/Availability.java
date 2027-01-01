package com.kiosq.zledger.storefront;

import com.kiosq.zledger.inventory.OrderStock;

/** Ketersediaan untuk pembeli. Angka persisnya hanya untuk petugas. */
public enum Availability {
    AVAILABLE, LOW, OUT;

    static Availability of(int available) {
        if (available <= 0) {
            return OUT;
        }
        return available <= OrderStock.LOW ? LOW : AVAILABLE;
    }
}
