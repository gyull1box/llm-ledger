package com.example.llmledger.domain.settlement;

import java.util.UUID;

public record Settlement(Hold hold, Outcome outcome, long streamedTokens, long chargedCredits,
                         Pricing pricing, ModelCharge modelCharge) {

    public Settlement(Hold hold, Outcome outcome, long streamedTokens, long chargedCredits, Pricing pricing) {
        this(hold, outcome, streamedTokens, chargedCredits, pricing, null);
    }

    public Settlement {
        if (streamedTokens < 0 || chargedCredits < 0 || chargedCredits > hold.reservedCredits()) {
            throw new IllegalArgumentException("Settlement exceeds reservation or contains negative usage");
        }
        if (outcome instanceof Outcome.ExpiredReclaimed && (streamedTokens != 0 || chargedCredits != 0)) {
            throw new IllegalArgumentException("An expired reclaimed hold cannot include charged usage");
        }
    }

    public record Hold(UUID requestId, UUID userId, String requestHash, long reservedCredits,
                       OptimizationDecision optimization, UUID quoteId) {
        public Hold(UUID requestId, UUID userId, String requestHash, long reservedCredits,
                    OptimizationDecision optimization) {
            this(requestId, userId, requestHash, reservedCredits, optimization, null);
        }
        public Hold {
            java.util.Objects.requireNonNull(optimization, "optimization");
        }

        public Hold(UUID requestId, UUID userId, String requestHash, long reservedCredits) {
            this(requestId, userId, requestHash, reservedCredits, new OptimizationDecision.Skipped());
        }
    }

    public record Pricing(Source source, String version, String model, long creditsPerToken) {
        public Pricing {
            if (creditsPerToken <= 0) {
                throw new IllegalArgumentException("Credits per token must be positive");
            }
        }

        public enum Source { PRIMARY, FALLBACK, CACHE }
    }

    public sealed interface Outcome {
        record Completed() implements Outcome {}
        record Failed() implements Outcome {}
        record Cancelled() implements Outcome {}
        record ExpiredReclaimed() implements Outcome {}

        default String code() {
            return switch (this) {
                case Completed ignored -> "COMPLETED";
                case Failed ignored -> "FAILED";
                case Cancelled ignored -> "CANCELLED";
                case ExpiredReclaimed ignored -> "EXPIRED_RECLAIMED";
            };
        }

        static Outcome fromCode(String value) {
            return switch (value) {
                case "COMPLETED" -> new Completed();
                case "FAILED" -> new Failed();
                case "CANCELLED" -> new Cancelled();
                case "EXPIRED_RECLAIMED" -> new ExpiredReclaimed();
                default -> throw new IllegalArgumentException("Unknown settlement outcome: " + value);
            };
        }
    }
}
