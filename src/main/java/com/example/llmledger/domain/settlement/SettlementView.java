package com.example.llmledger.domain.settlement;

import com.fasterxml.jackson.annotation.JsonProperty;

public sealed interface SettlementView {
    @JsonProperty("state")
    default String state() {
        return switch (this) {
            case Held ignored -> "HELD";
            case PendingLedger ignored -> "PENDING_LEDGER";
            case Recorded ignored -> "RECORDED";
        };
    }

    record Held(long heldCredits) implements SettlementView {}

    record PendingLedger(long heldCredits) implements SettlementView {}

    record Recorded(String outcome, long heldCredits, long settledCredits, long releasedCredits,
                    long streamedTokens, String billingSource, String pricingPolicyVersion,
                    String requestedModel, String executedModel, String provider,
                    long savedCredits) implements SettlementView {}
}
