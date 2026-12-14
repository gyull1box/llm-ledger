package com.example.llmledger.domain.preflight;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import java.util.UUID;

public record PromptQuote(UUID quoteId, String originalPrompt, String structuredOptimizedPrompt,
                          int originalMaxTokens, int optimizedMaxTokens, Quality quality,
                          Estimate estimate, List<Feedback> feedback,
                          String requestedModel, String pricingVersion, TaskComplexity complexity,
                          RoutingOption.Id recommendedOptionId, List<RoutingOption> recommendations,
                          String maskedPromptPreview,
                          @JsonInclude(JsonInclude.Include.NON_NULL) String originalPromptFingerprint,
                          @JsonInclude(JsonInclude.Include.NON_NULL) CostComparison costComparison) {
    public PromptQuote(UUID quoteId, String originalPrompt, String structuredOptimizedPrompt, int originalMaxTokens,
                       int optimizedMaxTokens, Quality quality, Estimate estimate, List<Feedback> feedback) {
        this(quoteId, originalPrompt, structuredOptimizedPrompt, originalMaxTokens, optimizedMaxTokens,
            quality, estimate, feedback, null, null, null, null, List.of(), null, null, null);
    }
    public PromptQuote {
        feedback = List.copyOf(feedback);
        recommendations = recommendations == null ? List.of() : List.copyOf(recommendations);
    }

    public PromptQuote withoutFingerprint() {
        return originalPromptFingerprint == null ? this : new PromptQuote(quoteId, originalPrompt, structuredOptimizedPrompt,
            originalMaxTokens, optimizedMaxTokens, quality, estimate, feedback, requestedModel, pricingVersion,
            complexity, recommendedOptionId, recommendations, maskedPromptPreview, null, costComparison);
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

