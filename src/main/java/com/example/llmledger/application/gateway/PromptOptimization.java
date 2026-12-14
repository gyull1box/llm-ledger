package com.example.llmledger.application.gateway;

import com.example.llmledger.domain.preflight.FeedbackType;
import com.example.llmledger.domain.preflight.PromptQuote.Estimate;
import com.example.llmledger.domain.preflight.PromptQuote.Feedback;
import com.example.llmledger.domain.preflight.PromptQuote.Quality;
import com.example.llmledger.domain.preflight.PromptRules;
import java.util.ArrayList;
import org.springframework.ai.tokenizer.JTokkitTokenCountEstimator;

public final class PromptOptimization {
    private static final PromptRules RULES = new PromptRules();
    private static final JTokkitTokenCountEstimator TOKENS = new JTokkitTokenCountEstimator();
    public static final String ALREADY_OPTIMIZED = "최적화로 예상 비용이 늘어 원본 프롬프트와 출력 상한을 유지했습니다.";

    private PromptOptimization() {}

    static Candidate propose(String original, int maxTokens) {
        int originalInput = TOKENS.estimate(original);
        var result = RULES.adaptive(original, maxTokens, originalInput);
        int optimizedInput = TOKENS.estimate(result.prompt());
        if (originalInput > 25 && optimizedInput >= originalInput && result.maxTokens() == maxTokens
                && result.feedback().stream().noneMatch(item -> item.type() == FeedbackType.ALREADY_OPTIMIZED)) {
            var compact = RULES.compact(original, maxTokens);
            int compactInput = TOKENS.estimate(compact.prompt());
            if (compactInput < originalInput) {
                return new Candidate(original, maxTokens, originalInput, compact, compactInput);
            }
        }
        return new Candidate(original, maxTokens, originalInput, result, optimizedInput);
    }

    public static PromptRules.Result legacyPreview(String original, int maxTokens) {
        return propose(original, maxTokens).atUniformRate().result();
    }

    record Candidate(String original, int maxTokens, int originalInputTokens, PromptRules.Result result,
                     int optimizedInputTokens) {
        Estimate estimate() {
            int originalTotal = originalInputTokens + maxTokens;
            int optimizedTotal = optimizedInputTokens + result.maxTokens();
            return new Estimate(originalInputTokens, optimizedInputTokens, Math.max(0, originalInputTokens - optimizedInputTokens),
                originalTotal, optimizedTotal, Math.max(0, originalTotal - optimizedTotal));
        }

        Candidate atUniformRate() {
            int affordableOutput = originalInputTokens + maxTokens - optimizedInputTokens;
            if (result.maxTokens() <= affordableOutput) {
                return this;
            }
            // Only tighten an output cap the optimizer already chose. Preserve a caller's original cap otherwise.
            if (result.maxTokens() < maxTokens && affordableOutput >= 300) {
                var adjusted = new PromptRules.Result(result.prompt(), affordableOutput, result.quality(), result.feedback());
                return new Candidate(original, maxTokens, originalInputTokens, adjusted, optimizedInputTokens);
            }
            return keepOriginal();
        }

        boolean originalRequired() {
            return originalReason() != null;
        }

        String originalReason() {
            return result.feedback().stream().filter(item -> item.type() == FeedbackType.ALREADY_OPTIMIZED)
                .map(Feedback::message).findFirst().orElse(null);
        }

        Candidate keepOriginal() {
            var feedback = new ArrayList<>(result.feedback().stream()
                .filter(item -> item.type() == FeedbackType.BROAD_REQUEST || item.type() == FeedbackType.MISSING_CONSTRAINTS)
                .toList());
            feedback.add(new Feedback(FeedbackType.ALREADY_OPTIMIZED, ALREADY_OPTIMIZED));
            int originalQuality = result.quality().before();
            return new Candidate(original, maxTokens, originalInputTokens,
                new PromptRules.Result(original, maxTokens, new Quality(originalQuality, originalQuality), feedback), originalInputTokens);
        }
    }
}
