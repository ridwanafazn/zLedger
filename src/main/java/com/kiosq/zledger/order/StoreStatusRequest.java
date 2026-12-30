package com.kiosq.zledger.order;

import jakarta.validation.constraints.NotNull;

/**
 * Langkah berikutnya yang dikerjakan toko.
 */
public record StoreStatusRequest(@NotNull(message = "Status wajib diisi") OrderStatus status) {
}
