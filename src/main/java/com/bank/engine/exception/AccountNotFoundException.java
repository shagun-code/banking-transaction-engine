package com.bank.engine.exception;

import com.bank.engine.model.TransactionStatus;

public class AccountNotFoundException extends BankingException {
    public AccountNotFoundException(String message) {
        super("ACCOUNT_NOT_FOUND", TransactionStatus.REJECTED, message);
    }
}
