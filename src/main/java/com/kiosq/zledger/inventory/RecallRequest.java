package com.kiosq.zledger.inventory;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.UUID;

/** Menarik satu batch dari semua lokasi. */
public record RecallRequest(@NotNull UUID lotId, @NotBlank @Size(max = 255) String reason) {
}
