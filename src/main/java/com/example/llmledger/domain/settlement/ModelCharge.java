package com.example.llmledger.domain.settlement;

import com.example.llmledger.domain.pricing.ModelTariff;
import java.util.Objects;

public record ModelCharge(String requestedModel, ModelTariff executedTariff, long savedCredits) {
    public ModelCharge {
        if (requestedModel == null || requestedModel.isBlank()) {
            throw new IllegalArgumentException("Requested model is required");
        }
        Objects.requireNonNull(executedTariff, "executedTariff");
        CreditAmount.validate(savedCredits);
    }
}

