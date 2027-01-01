package com.kiosq.zledger.dto;

import com.kiosq.zledger.domain.enums.AccountStatus;
import com.kiosq.zledger.domain.enums.AccountType;
import com.kiosq.zledger.domain.enums.Currency;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Response representasi akun.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AccountResponse {

    private UUID id;
    private String ownerId;
    private String accountName;
    private AccountType accountType;
    private Currency currency;
    private BigDecimal balance;
    private BigDecimal openingBalance;
    private AccountStatus status;
    private Long version;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}