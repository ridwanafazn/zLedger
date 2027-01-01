package com.kiosq.zledger.service;

import com.kiosq.zledger.dto.CouponResponse;
import com.kiosq.zledger.infrastructure.ResourceConflictException;
import com.kiosq.zledger.infrastructure.Rupiah;
import jakarta.persistence.EntityNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * Voucher yang sudah dimiliki pembeli, dan pemakaiannya di pesanan.
 */
@Service
@RequiredArgsConstructor
public class CouponService implements CouponPort {

    /** Penukaran yang dibatalkan admin mengembalikan poinnya, jadi voucher-nya tidak berlaku lagi. */
    private static final String OWNED = """
            SELECT r.id, v.code, v.name, v.description, v.discount_amount, v.min_spend, v.ends_at, r.used_order_id
              FROM voucher_redemptions r JOIN vouchers v ON v.id = r.voucher_id
             WHERE r.owner_id = :owner
               AND NOT EXISTS (SELECT 1 FROM journal_transactions j WHERE j.reversal_of_id = r.transaction_id)
            """;

    private final JdbcClient jdbc;

    @Transactional(readOnly = true)
    public List<CouponResponse> mine(String ownerId) {
        return jdbc.sql(OWNED + " ORDER BY r.redeemed_at DESC LIMIT 100")
                .param("owner", ownerId).query(CouponService::map).list();
    }

    /** Dibatasi 5 detik, supaya pasti selesai sebelum saga yang tidak menerima jawabannya mulai membatalkan. */
    @Override
    @Transactional(timeout = 5)
    public BigDecimal claim(UUID redemptionId, String ownerId, UUID orderId, BigDecimal subtotal) {
        // Kunci dulu, baru baca: pembatalan penukaran yang selesai selagi menunggu hanya terlihat kueri berikutnya.
        jdbc.sql("SELECT id FROM voucher_redemptions WHERE id = ? AND owner_id = ? FOR UPDATE")
                .params(redemptionId, ownerId).query(UUID.class).optional();
        CouponResponse coupon = jdbc.sql(OWNED + " AND r.id = :id")
                .param("owner", ownerId).param("id", redemptionId).query(CouponService::map).optional()
                .orElseThrow(() -> new EntityNotFoundException("Voucher tidak ditemukan: " + redemptionId));
        if (orderId.equals(coupon.usedOrderId())) {
            return coupon.discountAmount();
        }
        if (coupon.usedOrderId() != null) {
            throw new ResourceConflictException("Voucher " + coupon.name() + " sudah dipakai di pesanan lain");
        }
        if (!coupon.usable()) {
            throw new IllegalArgumentException(coupon.discountAmount().signum() == 0
                    ? "Voucher " + coupon.name() + " bukan potongan belanja"
                    : "Voucher " + coupon.name() + " sudah lewat masa berlakunya");
        }
        if (subtotal.compareTo(coupon.minSpend()) < 0) {
            throw new IllegalArgumentException("Voucher " + coupon.name() + " berlaku untuk belanja minimal "
                    + Rupiah.format(coupon.minSpend()));
        }
        jdbc.sql("UPDATE voucher_redemptions SET used_order_id = ? WHERE id = ?")
                .params(orderId, redemptionId).update();
        return coupon.discountAmount();
    }

    @Override
    @Transactional
    public void release(UUID orderId) {
        jdbc.sql("UPDATE voucher_redemptions SET used_order_id = NULL WHERE used_order_id = ?")
                .param(orderId).update();
    }

    private static CouponResponse map(ResultSet rs, int row) throws SQLException {
        BigDecimal discount = rupiah(rs, "discount_amount");
        LocalDateTime endsAt = rs.getTimestamp("ends_at").toLocalDateTime();
        UUID usedBy = rs.getObject("used_order_id", UUID.class);
        return new CouponResponse(rs.getObject("id", UUID.class), rs.getString("code"), rs.getString("name"),
                rs.getString("description"), discount, rupiah(rs, "min_spend"), endsAt, usedBy,
                usedBy == null && discount.signum() > 0 && !LocalDateTime.now().isAfter(endsAt));
    }

    private static BigDecimal rupiah(ResultSet rs, String column) throws SQLException {
        return rs.getBigDecimal(column).setScale(0, RoundingMode.UNNECESSARY);
    }
}
