package com.kiosq.zledger.dto;

/**
 * Pesan yang gagal diproses consumer pada satu topik.
 *
 * @param topic    topik asal pesan
 * @param waiting  jumlah pesan di {@code <topic>.dlt} yang belum dikirim ulang
 * @param replayed jumlah pesan yang dikirim ulang oleh permintaan ini
 */
public record DeadLetterResponse(String topic, long waiting, int replayed) {
}
