package com.bank.engine.exception;

import com.bank.engine.model.TransactionStatus;

public class InsufficientBalanceException extends BankingException {
    public InsufficientBalanceException(String message) {
        super("INSUFFICIENT_BALANCE", TransactionStatus.FAILED, message);
    }
}
