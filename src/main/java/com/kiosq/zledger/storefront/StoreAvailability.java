package com.kiosq.zledger.storefront;

import com.kiosq.zledger.dto.LocationResponse;

/** Ketersediaan satu produk di satu toko. */
public record StoreAvailability(LocationResponse location, Availability availability) {
}
