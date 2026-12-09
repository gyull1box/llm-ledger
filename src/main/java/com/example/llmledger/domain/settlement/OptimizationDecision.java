package com.example.llmledger.domain.settlement;

public sealed interface OptimizationDecision {
    record Accepted(int originalEstimatedTokens, int savedTokens) implements OptimizationDecision {
        public Accepted {
            if (originalEstimatedTokens < 0 || savedTokens < 0 || savedTokens > originalEstimatedTokens) {
                throw new IllegalArgumentException("Invalid optimization token estimates");
            }
        }
    }

    record Rejected(int originalEstimatedTokens) implements OptimizationDecision {
        public Rejected {
            if (originalEstimatedTokens < 0) {
                throw new IllegalArgumentException("Original token estimate must be nonnegative");
            }
        }
    }

    record Skipped() implements OptimizationDecision {
        @Override
        public int originalEstimatedTokens() {
            return 0;
        }
    }

    int originalEstimatedTokens();

    default int savedTokens() {
        return 0;
    }

    default String status() {
        return switch (this) {
            case Accepted ignored -> "ACCEPTED";
            case Rejected ignored -> "REJECTED";
            case Skipped ignored -> "SKIPPED";
        };
    }
}
