package com.example.llmledger.domain.settlement;

public final class CreditAmount {
    // Redis Lua numbers must represent credit amounts exactly.
    public static final long MAX = (1L << 53) - 1;

    private CreditAmount() {}

    public static long validate(long amount) {
        if (amount < 0 || amount > MAX) {
            throw new IllegalArgumentException("Credit amount exceeds the exact Redis range");
        }
        return amount;
    }
}

