package com.kiosq.zledger.order;

import jakarta.validation.constraints.PositiveOrZero;

/**
 * Pembagian pembayaran. Jumlah keduanya harus sama dengan total pesanan.
 */
public record PayRequest(@PositiveOrZero(message = "Saldo tidak boleh negatif") long idr,
                         @PositiveOrZero(message = "Poin tidak boleh negatif") long points) {
}
