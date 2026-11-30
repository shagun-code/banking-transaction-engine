package com.bank.engine.exception;

import com.bank.engine.model.TransactionStatus;

public class DuplicateTransactionException extends BankingException {
    public DuplicateTransactionException(String message) {
        super("DUPLICATE_TRANSACTION", TransactionStatus.REJECTED, message);
    }
}
