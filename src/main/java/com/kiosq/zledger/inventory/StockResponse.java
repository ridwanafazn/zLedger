package com.kiosq.zledger.inventory;

/** Stok satu barang di satu lokasi. */
public record StockResponse(String sku, String name, String unit, int onHand, int reserved, int available) {
}
