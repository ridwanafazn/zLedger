package com.kiosq.zledger.storefront;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.kiosq.zledger.catalog.ProductResponse;

/**
 * Produk beserta ketersediaannya di toko yang diminta.
 *
 * @param availability {@code null} bila toko tidak disebut, atau toko itu tidak menjualnya
 */
public record ShelfProduct(@JsonUnwrapped ProductResponse product, Availability availability) {
}
