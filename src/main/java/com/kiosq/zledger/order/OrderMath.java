package com.kiosq.zledger.order;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/**
 * Pembulatan uang pesanan (ADR-009). Semua nilai rupiah dan poin adalah bilangan bulat.
 */
final class OrderMath {

    private static final long IDR_PER_POINT = 1_000;

    /** Nilai yang dikembalikan. {@code total} adalah hak pembeli, {@code subsidy} kembali ke kantor pusat. */
    record Refund(long idr, long points, long subsidy) {

        long total() {
            return idr + points;
        }

        Refund minus(Refund other) {
            return new Refund(idr - other.idr, points - other.points, subsidy - other.subsidy);
        }
    }

    record Line(long unitPrice, int quantity, long discount, int refunded) {
        long amount() {
            return unitPrice * quantity;
        }
    }

    private OrderMath() {
    }

    /** Potongan dibagi menurut nilai baris, dibulatkan ke bawah; sisanya ke baris yang masih muat. */
    static long[] splitDiscount(List<Long> amounts, long discount) {
        long subtotal = amounts.stream().mapToLong(Long::longValue).sum();
        long[] shares = new long[amounts.size()];
        long left = discount;
        for (int i = 0; i < shares.length; i++) {
            shares[i] = share(discount, amounts.get(i), subtotal);
            left -= shares[i];
        }
        for (int i = 0; i < shares.length && left > 0; i++) {
            long extra = Math.min(left, amounts.get(i) - shares[i]);
            shares[i] += extra;
            left -= extra;
        }
        return shares;
    }

    /**
     * Total yang harus sudah kembali untuk semua barang yang di-refund sejauh ini. Pengembalian berikutnya adalah
     * selisihnya, jadi pembulatan tidak menumpuk dan jumlah akhirnya tepat sama dengan pembayaran.
     */
    static Refund cumulative(List<Line> lines, long total, long paidPoints) {
        long gross = 0;
        long subsidy = 0;
        for (Line line : lines) {
            gross += line.unitPrice() * line.refunded();
            subsidy += share(line.discount(), line.refunded(), line.quantity());
        }
        long customer = gross - subsidy;
        long points = share(paidPoints, customer, total);
        return new Refund(customer - points, points, subsidy);
    }

    static long points(long idr) {
        return idr / IDR_PER_POINT;
    }

    /** {@code floor(value × part / whole)}; hasil kalinya bisa melebihi {@code long}. */
    private static long share(long value, long part, long whole) {
        return BigDecimal.valueOf(value).multiply(BigDecimal.valueOf(part))
                .divide(BigDecimal.valueOf(whole), 0, RoundingMode.DOWN).longValueExact();
    }
}
