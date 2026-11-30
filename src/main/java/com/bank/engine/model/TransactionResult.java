package com.bank.engine.model;

public record TransactionResult(
    String transactionId,
    TransactionStatus status,
    String message,
    String errorCategory,
    long durationMs
) {}
