package com.bank.engine.exception;

import com.bank.engine.model.TransactionStatus;

public abstract class BankingException extends RuntimeException {
    private final String errorCategory;
    private final TransactionStatus targetStatus;

    protected BankingException(String errorCategory, TransactionStatus targetStatus, String message) {
        super(message);
        this.errorCategory = errorCategory;
        this.targetStatus = targetStatus;
    }

    public String getErrorCategory() {
        return errorCategory;
    }

    public TransactionStatus getTargetStatus() {
        return targetStatus;
    }
}
