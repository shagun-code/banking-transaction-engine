package com.bank.engine.model;

import java.math.BigDecimal;

public record TransactionRequest(
    String transactionId,
    String sourceAccount,
    String destinationAccount,
    BigDecimal amount,
    TransactionType type
) {}
