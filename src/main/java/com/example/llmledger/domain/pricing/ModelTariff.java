package com.example.llmledger.domain.pricing;

import com.example.llmledger.domain.settlement.CreditAmount;
import java.util.Objects;

public record ModelTariff(String model, LlmProvider provider,
                          long inputUnitPrice, long outputUnitPrice, long cachedInputUnitPrice) {

    public ModelTariff {
        Objects.requireNonNull(provider, "provider");
        if (model == null || model.isBlank() || inputUnitPrice <= 0 || outputUnitPrice <= 0
                || cachedInputUnitPrice < 0 || cachedInputUnitPrice > inputUnitPrice) {
            throw new IllegalArgumentException("Invalid tariff for model " + model);
        }
        CreditAmount.validate(inputUnitPrice);
        CreditAmount.validate(outputUnitPrice);
    }

    public long estimateHold(long inputTokens, long maxOutputTokens) {
        return cost(inputTokens, 0, maxOutputTokens);
    }

    public long cost(long inputTokens, long cachedInputTokens, long outputTokens) {
        if (inputTokens < 0 || cachedInputTokens < 0 || cachedInputTokens > inputTokens || outputTokens < 0) {
            throw new IllegalArgumentException("Invalid token counts");
        }
        long inputCost = Math.multiplyExact(inputTokens - cachedInputTokens, inputUnitPrice);
        long cachedInputCost = Math.multiplyExact(cachedInputTokens, cachedInputUnitPrice);
        long outputCost = Math.multiplyExact(outputTokens, outputUnitPrice);
        return CreditAmount.validate(Math.addExact(Math.addExact(inputCost, cachedInputCost), outputCost));
    }
}

