package com.kiosq.zledger.order;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;

class OrderMathTest {

    @Test
    @DisplayName("Potongan terbagi habis dan tidak pernah melebihi nilai barisnya")
    void discountIsFullySplit() {
        assertThat(OrderMath.splitDiscount(List.of(33_333L, 33_333L, 33_334L), 10_000)).containsExactly(3_334, 3_333, 3_333);
        Random random = new Random(7);
        for (int i = 0; i < 2_000; i++) {
            List<Long> amounts = random.longs(1 + random.nextInt(50), 1, 5_000_000).boxed().toList();
            long subtotal = amounts.stream().mapToLong(Long::longValue).sum();
            long discount = random.nextLong(subtotal);
            long[] shares = OrderMath.splitDiscount(amounts, discount);
            long sum = 0;
            for (int line = 0; line < shares.length; line++) {
                assertThat(shares[line]).isBetween(0L, amounts.get(line));
                sum += shares[line];
            }
            assertThat(sum).isEqualTo(discount);
        }
    }

    @Test
    @DisplayName("Pengembalian bertahap dengan urutan apa pun berjumlah tepat sama dengan pembayaran")
    void partialRefundsAddUp() {
        Random random = new Random(11);
        for (int i = 0; i < 2_000; i++) {
            int count = 1 + random.nextInt(8);
            long[] price = random.longs(count, 100, 200_000).toArray();
            int[] quantity = random.ints(count, 1, 12).toArray();
            int[] refunded = new int[count];
            List<Long> amounts = new ArrayList<>();
            for (int line = 0; line < count; line++) {
                amounts.add(price[line] * quantity[line]);
            }
            long subtotal = amounts.stream().mapToLong(Long::longValue).sum();
            long discount = random.nextLong(subtotal);
            long total = subtotal - discount;
            long points = random.nextLong(total + 1);
            long[] discounts = OrderMath.splitDiscount(amounts, discount);

            OrderMath.Refund done = new OrderMath.Refund(0, 0, 0);
            while (java.util.stream.IntStream.range(0, count).anyMatch(line -> refunded[line] < quantity[line])) {
                int line = random.nextInt(count);
                refunded[line] += random.nextInt(quantity[line] - refunded[line] + 1);
                List<OrderMath.Line> lines = new ArrayList<>();
                for (int l = 0; l < count; l++) {
                    lines.add(new OrderMath.Line(price[l], quantity[l], discounts[l], refunded[l]));
                }
                OrderMath.Refund next = OrderMath.cumulative(lines, total, points);
                OrderMath.Refund step = next.minus(done);
                assertThat(List.of(step.points(), step.subsidy(), step.total())).allMatch(value -> value >= 0);
                assertThat(step.idr()).isGreaterThanOrEqualTo(0);
                done = next;
            }
            assertThat(done).isEqualTo(new OrderMath.Refund(total - points, points, discount));
        }
    }
}
