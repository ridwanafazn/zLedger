package com.kiosq.zledger.order;

import com.kiosq.zledger.infrastructure.Rupiah;

/**
 * Total yang dilihat pembeli berbeda dari hitungan server.
 */
public class PriceChangedException extends RuntimeException {

    PriceChangedException(long total) {
        super("Harga berubah. Total sekarang " + Rupiah.format(total));
    }
}
