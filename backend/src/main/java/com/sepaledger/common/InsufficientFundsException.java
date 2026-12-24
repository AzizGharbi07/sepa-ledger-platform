package com.sepaledger.common;

public class InsufficientFundsException extends ConflictException {

    public InsufficientFundsException(String message) {
        super("INSUFFICIENT_FUNDS", message);
    }
}
