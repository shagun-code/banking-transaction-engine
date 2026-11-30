package com.bank.engine.exception;

import com.bank.engine.model.TransactionStatus;

public class InvalidTransactionException extends BankingException {
    public InvalidTransactionException(String message) {
        super("INVALID_TRANSACTION", TransactionStatus.REJECTED, message);
    }
}
