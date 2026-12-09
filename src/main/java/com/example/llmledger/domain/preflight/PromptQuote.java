package com.example.llmledger.domain.preflight;

import java.util.List;
import java.util.UUID;

public record PromptQuote(UUID quoteId, String originalPrompt, String structuredOptimizedPrompt,
                          int originalMaxTokens, int optimizedMaxTokens, Quality quality,
                          Estimate estimate, List<Feedback> feedback,
                          String requestedModel, String pricingVersion, TaskComplexity complexity,
                          RoutingOption.Id recommendedOptionId, List<RoutingOption> recommendations) {
    public PromptQuote(UUID quoteId, String originalPrompt, String structuredOptimizedPrompt, int originalMaxTokens,
                       int optimizedMaxTokens, Quality quality, Estimate estimate, List<Feedback> feedback) {
        this(quoteId, originalPrompt, structuredOptimizedPrompt, originalMaxTokens, optimizedMaxTokens,
            quality, estimate, feedback, null, null, null, null, List.of());
    }
    public PromptQuote {
        feedback = List.copyOf(feedback);
        recommendations = recommendations == null ? List.of() : List.copyOf(recommendations);
    }

    public record Quality(int before, int after) {}

    public record Estimate(int originalInputTokens, int optimizedInputTokens, int savedInputTokens,
                           int originalEstimatedTokens, int optimizedEstimatedTokens, int savedTokens) {}

    public record Feedback(FeedbackType type, String message, Long cacheId, Double similarity) {
        public Feedback(FeedbackType type, String message) {
            this(type, message, null, null);
        }
    }
}

