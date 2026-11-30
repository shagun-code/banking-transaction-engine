package com.bank.engine.model;

import java.math.BigDecimal;

public record Account(
    String accountId,
    String customerId,
    BigDecimal balance,
    String status
) {
    public boolean isActive() {
        return "ACTIVE".equalsIgnoreCase(status);
    }
}
