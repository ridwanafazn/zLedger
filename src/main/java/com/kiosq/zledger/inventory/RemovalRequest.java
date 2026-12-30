package com.kiosq.zledger.inventory;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

import java.util.UUID;

/** Barang sudah diambil dari rak. {@code quantity} adalah jumlah yang dilihat petugas di layar. */
public record RemovalRequest(@NotNull UUID locationId, @NotNull UUID lotId, @NotNull @Min(1) Integer quantity) {
}
