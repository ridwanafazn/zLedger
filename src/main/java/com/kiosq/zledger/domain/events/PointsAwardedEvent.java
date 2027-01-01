package com.kiosq.zledger.domain.events;

import com.kiosq.zledger.domain.enums.Currency;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * Payload topik {@code loyalty-points-awarded}: sebuah pembayaran berhak atas A_Poin.
 * <p>
 * Consumer mengkreditkan poin berdasarkan {@code transactionId}; {@code amount} hanya informasi.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PointsAwardedEvent {

    public static final String TOPIC = "loyalty-points-awarded";

    private String transactionId;
    private String ownerId;
    private Currency currency;
    private BigDecimal amount;
    private LocalDateTime awardedAt;
    private String description;
}