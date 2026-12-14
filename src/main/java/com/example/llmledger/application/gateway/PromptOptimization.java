package com.example.llmledger.application.gateway;

import com.example.llmledger.domain.preflight.FeedbackType;
import com.example.llmledger.domain.preflight.PromptQuote.Estimate;
import com.example.llmledger.domain.preflight.PromptQuote.Feedback;
import com.example.llmledger.domain.preflight.PromptQuote.Quality;
import com.example.llmledger.domain.preflight.PromptRules;
import com.example.llmledger.domain.preflight.TaskComplexity;
import java.util.ArrayList;
import java.util.List;
import org.springframework.ai.tokenizer.JTokkitTokenCountEstimator;

public final class PromptOptimization {
    private static final PromptRules RULES = new PromptRules();
    private static final JTokkitTokenCountEstimator TOKENS = new JTokkitTokenCountEstimator();
    public static final String ALREADY_OPTIMIZED = "비용 한도 안에서 추가 구조화를 생략했습니다.";

    private PromptOptimization() {}

    static Candidate propose(String original, int maxTokens) {
        return formatStep(classifyStep(cleanNoiseStep(protectStep(original, maxTokens))));
    }

    private static OptimizationContext<PromptRules.ProtectedPrompt> protectStep(String original, int maxTokens) {
        try (var session = new PiiMaskingSession(ChatInput.text(original))) {
            var masked = session.maskedInput().messages().getFirst().content();
            var feedback = session.hasSensitiveData()
                ? List.of(new Feedback(FeedbackType.PII_MASKED_WARNING, "민감정보를 감지해 미리보기에 마스킹을 적용했습니다."))
                : List.<Feedback>of();
            return new OptimizationContext<>(maxTokens, TOKENS.estimate(masked), feedback, RULES.protect(masked));
        }
    }

    private static OptimizationContext<PromptRules.Prepared> cleanNoiseStep(OptimizationContext<PromptRules.ProtectedPrompt> context) {
        return context.advance(RULES.clean(context.step()));
    }

    private static OptimizationContext<PromptRules.Classified> classifyStep(OptimizationContext<PromptRules.Prepared> context) {
        return context.advance(RULES.classify(context.step(), TOKENS.estimate(context.step().cleanedText())));
    }

    private static Candidate formatStep(OptimizationContext<PromptRules.Classified> context) {
        var classified = context.step();
        var prepared = classified.prepared();
        var formatted = RULES.format(classified, context.maxTokens());
        var fallbackFeedback = new ArrayList<>(context.feedback());
        fallbackFeedback.addAll(prepared.feedback());
        formatted.feedback().stream().filter(item -> item.type() == FeedbackType.BROAD_REQUEST
            || item.type() == FeedbackType.MISSING_CONSTRAINTS).forEach(fallbackFeedback::add);
        var feedback = new ArrayList<>(context.feedback());
        feedback.addAll(formatted.feedback());
        if (feedback.stream().anyMatch(item -> item.type() == FeedbackType.BROAD_REQUEST)) {
            addGuideExamples(feedback);
        }
        var result = new PromptRules.Result(formatted.prompt(), formatted.maxTokens(), formatted.quality(), feedback);
        return new Candidate(prepared.input().protectedText(), context.maxTokens(), context.protectedInputTokens(),
            prepared.cleanedText(), classified.inputTokens(), result, TOKENS.estimate(result.prompt()),
            classified.complexity(), fallbackFeedback);
    }

    private static void addGuideExamples(List<Feedback> feedback) {
        feedback.add(new Feedback(FeedbackType.GUIDE_EXAMPLE, "범위: 첨부한 자료에서 결제 실패와 관련된 부분만 다뤄 주세요."));
        feedback.add(new Feedback(FeedbackType.GUIDE_EXAMPLE, "조건: 확인되지 않은 내용은 추측하지 말고 별도로 표시해 주세요."));
        feedback.add(new Feedback(FeedbackType.GUIDE_EXAMPLE, "대상: 프로젝트를 처음 접하는 팀원이 이해할 수 있게 작성해 주세요."));
        feedback.add(new Feedback(FeedbackType.GUIDE_EXAMPLE, "요청: 핵심 내용과 다음 조치를 표로 정리해 주세요."));
    }

    public static PromptRules.Result legacyPreview(String original, int maxTokens) {
        return propose(original, maxTokens).atUniformRate().result();
    }

    private record OptimizationContext<T>(int maxTokens, int protectedInputTokens, List<Feedback> feedback, T step) {
        <S> OptimizationContext<S> advance(S next) {
            return new OptimizationContext<>(maxTokens, protectedInputTokens, feedback, next);
        }
    }

    record Candidate(String original, int maxTokens, int originalInputTokens, String cleaned, int cleanedInputTokens,
                     PromptRules.Result result, int optimizedInputTokens, TaskComplexity complexity,
                     List<Feedback> fallbackFeedback) {
        Candidate {
            fallbackFeedback = List.copyOf(fallbackFeedback);
        }

        Estimate estimate() {
            int originalTotal = originalInputTokens + maxTokens;
            int optimizedTotal = optimizedInputTokens + result.maxTokens();
            return new Estimate(originalInputTokens, optimizedInputTokens, Math.max(0, originalInputTokens - optimizedInputTokens),
                originalTotal, optimizedTotal, Math.max(0, originalTotal - optimizedTotal));
        }

        Candidate atUniformRate() {
            return costGuardStep(1, 1, true);
        }

        Candidate costGuardStep(long inputRate, long outputRate, boolean canTightenStructure) {
            int affordable = affordableOutput(optimizedInputTokens, inputRate, outputRate);
            if (result.maxTokens() <= affordable) {
                return this;
            }
            // The demo reserves credits at a uniform rate. Tighten an already reduced cap before discarding useful structure.
            if (canTightenStructure && result.maxTokens() < maxTokens && affordable >= 300) {
                return withResult(result.prompt(), affordable, result.quality(), result.feedback(), optimizedInputTokens);
            }
            var feedback = new ArrayList<>(fallbackFeedback);
            feedback.add(new Feedback(FeedbackType.COST_GUARD,
                "구조화하면 예상 크레딧이 늘어나므로 적용하지 않았습니다. 범위, 조건, 대상과 원하는 결과를 구체화해 주세요."));
            addGuideExamples(feedback);
            feedback.add(new Feedback(FeedbackType.ALREADY_OPTIMIZED, ALREADY_OPTIMIZED));
            int budget = Math.min(maxTokens, affordableOutput(cleanedInputTokens, inputRate, outputRate));
            if (budget < 1) {
                throw new IllegalArgumentException("정제한 프롬프트와 최소 출력 예산이 원본 견적을 초과합니다.");
            }
            return withResult(cleaned, budget, result.quality(), feedback, cleanedInputTokens);
        }

        String originalReason() {
            if (!original.equals(result.prompt()) || maxTokens != result.maxTokens()) {
                return null;
            }
            return result.feedback().stream().filter(item -> item.type() == FeedbackType.ALREADY_OPTIMIZED
                    || item.type() == FeedbackType.BROAD_REQUEST)
                .map(Feedback::message).findFirst().orElse(null);
        }

        private int affordableOutput(int inputTokens, long inputRate, long outputRate) {
            long baseline = Math.addExact(Math.multiplyExact((long) originalInputTokens, inputRate),
                Math.multiplyExact((long) maxTokens, outputRate));
            if (inputTokens > baseline / inputRate) {
                return 0;
            }
            return (int) Math.min((baseline - inputTokens * inputRate) / outputRate, maxTokens);
        }

        private Candidate withResult(String prompt, int budget, Quality quality, List<Feedback> feedback, int inputTokens) {
            return new Candidate(original, maxTokens, originalInputTokens, cleaned, cleanedInputTokens,
                new PromptRules.Result(prompt, budget, quality, feedback), inputTokens, complexity, fallbackFeedback);
        }
    }
}
