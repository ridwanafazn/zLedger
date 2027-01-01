package com.kiosq.zledger.inventory;

import lombok.Getter;

/**
 * Stok yang bisa dipakai lebih sedikit daripada yang diminta.
 */
@Getter
public class InsufficientStockException extends RuntimeException {

    private final String sku;
    private final int available;

    public InsufficientStockException(String sku, int available) {
        super("Stok " + sku + " tidak cukup, tersisa " + available);
        this.sku = sku;
        this.available = available;
    }
}
