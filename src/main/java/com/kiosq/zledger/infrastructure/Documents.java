package com.kiosq.zledger.infrastructure;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;

/**
 * Yang sama di semua dokumen usaha: nomor yang dibacakan orang, sidik isi permintaan, dan tanggal kerja.
 */
public final class Documents {

    private static final ZoneId JAKARTA = ZoneId.of("Asia/Jakarta");
    /** Tanpa huruf dan angka yang mirip, karena nomornya dibacakan. */
    private static final char[] ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ".toCharArray();
    private static final SecureRandom RANDOM = new SecureRandom();

    private Documents() {
    }

    /** Aplikasi berjalan di UTC, tetapi tanggal kedaluwarsa dan nomor dokumen mengikuti toko. */
    public static LocalDate today() {
        return LocalDate.now(JAKARTA);
    }

    /** Tengah malam WIB sebagai waktu UTC, seperti yang disimpan ledger. */
    public static LocalDateTime startOf(LocalDate date) {
        return LocalDateTime.ofInstant(date.atStartOfDay(JAKARTA).toInstant(), ZoneOffset.UTC);
    }

    /** Delapan karakter: dengan enam, nomor kembar sudah muncul pada 35.000 pesanan sehari. */
    public static String number(String prefix) {
        StringBuilder number = new StringBuilder(prefix).append('-')
                .append(today().format(DateTimeFormatter.ofPattern("yyMMdd"))).append('-');
        for (int i = 0; i < 8; i++) {
            number.append(ALPHABET[RANDOM.nextInt(ALPHABET.length)]);
        }
        return number.toString();
    }

    /** SHA-256 dari isi record permintaan, untuk mengenali kunci yang sama dengan isi berbeda. */
    public static String fingerprint(Record request) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(request.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    public static String requireKey(String key) {
        if (key.isBlank() || key.length() > 128) {
            throw new IllegalArgumentException("X-Idempotency-Key harus 1 sampai 128 karakter");
        }
        return key;
    }

    /** Kunci yang sama hanya boleh mengulang permintaan yang sama. */
    public static void requireSame(String earlierHash, String hash) {
        if (!earlierHash.equals(hash)) {
            throw new IdempotencyRejectedException("X-Idempotency-Key ini sudah dipakai untuk isian yang berbeda");
        }
    }

    public static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
