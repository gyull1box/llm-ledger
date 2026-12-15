package com.example.llmledger.application.gateway;

import com.example.llmledger.domain.preflight.Clarification;
import com.example.llmledger.domain.preflight.FeedbackType;
import com.example.llmledger.domain.preflight.PromptQuote.Estimate;
import com.example.llmledger.domain.preflight.PromptQuote.Feedback;
import com.example.llmledger.domain.preflight.PromptQuote.Quality;
import com.example.llmledger.domain.preflight.PromptRules;
import com.example.llmledger.domain.preflight.PromptCompiler;
import com.example.llmledger.application.port.CompilerClient;
import com.example.llmledger.domain.preflight.PromptCompilation;
import reactor.core.publisher.Mono;
import com.example.llmledger.domain.preflight.TaskComplexityClassifier;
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

    static Mono<Candidate> compile(CompilerClient client, String original, int maxTokens,
                                   long inputRate, long outputRate, boolean uniformGuard) {
        return Mono.defer(() -> {
            var context = protectStep(original, maxTokens);
            String masked = PromptCompilation.standardize(context.step().protectedText());
            return Mono.defer(() -> client.compile(masked))
                .filter(response -> response.prompt() == null || PromptCompiler.preservesProtectedData(masked, response.prompt()))
                .onErrorResume(error -> Mono.empty())
                .map(response -> remote(context, masked, response))
                .switchIfEmpty(Mono.fromSupplier(() -> local(context, inputRate, outputRate, uniformGuard)));
        });
    }

    private static Candidate remote(OptimizationContext<PromptRules.ProtectedPrompt> context,
                                    String masked, PromptCompilation.Compilation response) {
        int budget = context.maxTokens();
        String mode = response.rules().getFirst();
        boolean pending = response.prompt() == null;
        String prompt = pending ? masked : response.prompt();
        var notes = new ArrayList<>(context.feedback());
        var source = new Feedback(FeedbackType.COMPILER_SOURCE, "GEMINI");
        notes.add(source);
        notes.add(new Feedback(FeedbackType.COMPILER_MODE, mode));
        notes.add(new Feedback(FeedbackType.COMPILER_INTENT, response.intent()));
        response.rules().stream().skip(1).forEach(rule -> notes.add(new Feedback(FeedbackType.COMPILER_RULE, rule)));
        if (pending) {
            notes.add(new Feedback(FeedbackType.BROAD_REQUEST, "요청 보완 전까지 실행과 비용 절감 보류"));
            response.questions().forEach(question -> notes.add(new Feedback(FeedbackType.CLARIFICATION_QUESTION, question)));
        }
        int cap = pending ? budget : Math.min(budget, mode.equals("MODE_2") ? 300 : Math.max(300, budget / 2));
        var result = new PromptRules.Result(prompt, cap, pending ? new Quality(75, 75) : new Quality(85, 100), notes);
        var deferred = new ArrayList<>(context.feedback());
        deferred.add(source);
        deferred.add(PromptCompiler.CLARIFY);
        int baseline = TOKENS.estimate(masked);
        return new Candidate(masked, budget, baseline, masked, baseline, result, TOKENS.estimate(prompt),
            new TaskComplexityClassifier().classify(masked, baseline), deferred);
    }

    private static Candidate local(OptimizationContext<PromptRules.ProtectedPrompt> context,
                                   long inputRate, long outputRate, boolean uniformGuard) {
        int maxTokens = context.maxTokens();
        var input = context.step();
        int baseline = context.protectedInputTokens();
        var complexity = new TaskComplexityClassifier().classify(input.protectedText(), baseline);
        var deferred = new ArrayList<>(context.feedback());
        deferred.add(PromptCompiler.CLARIFY);
        var source = new Feedback(FeedbackType.COMPILER_SOURCE, "LOCAL_FALLBACK");
        deferred.add(source);
        var candidates = PromptCompiler.candidates(input, maxTokens).stream().map(compiled -> {
            var notes = new ArrayList<>(context.feedback());
            notes.add(source);
            notes.addAll(compiled.feedback());
            var result = new PromptRules.Result(compiled.prompt(), compiled.maxTokens(), compiled.quality(), notes);
            return new Candidate(input.protectedText(), maxTokens, baseline, input.protectedText(), baseline,
                result, TOKENS.estimate(result.prompt()), complexity, deferred);
        }).toList();
        // The gateway's reservation uses a uniform token rate independently of the model comparison.
        var best = candidates.stream().filter(c -> !uniformGuard || c.estimate().savedTokens() >= 0)
            .max(java.util.Comparator.comparingLong((Candidate c) -> c.savedCredits(inputRate, outputRate))
                .thenComparingInt(c -> c.estimate().savedTokens())).orElse(candidates.getFirst());
        return uniformGuard ? best.atUniformRate() : best;
    }

    private static OptimizationContext<PromptRules.ProtectedPrompt> protectStep(String original, int maxTokens) {
        try (var session = new PiiMaskingSession(ChatInput.text(original), true)) {
            var masked = session.maskedInput().messages().getFirst().content();
            var feedback = session.hasSensitiveData()
                ? List.of(new Feedback(FeedbackType.PII_MASKED_WARNING, session.maskingSummary()))
                : List.<Feedback>of();
            String envelope = masked.strip();
            int start = envelope.lastIndexOf("<user_input>");
            if ((start == 0 || start > 0 && envelope.substring(0, start).stripTrailing().endsWith("# Input Data"))
                    && envelope.endsWith("</user_input>")) {
                masked = envelope.substring(start + "<user_input>".length(), envelope.length() - "</user_input>".length()).strip();
            }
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
        var result = new PromptRules.Result(formatted.prompt(), formatted.maxTokens(), formatted.quality(), feedback);
        return new Candidate(prepared.input().protectedText(), context.maxTokens(), context.protectedInputTokens(),
            prepared.cleanedText(), classified.inputTokens(), result, TOKENS.estimate(result.prompt()),
            classified.complexity(), fallbackFeedback);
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
            return new Estimate(originalInputTokens, optimizedInputTokens, originalInputTokens - optimizedInputTokens,
                originalTotal, optimizedTotal, originalTotal - optimizedTotal);
        }

        Candidate atUniformRate() {
            return costGuardStep(1, 1, true);
        }

        long savedCredits(long inputRate, long outputRate) {
            return Math.addExact(Math.multiplyExact(originalInputTokens - optimizedInputTokens, inputRate),
                Math.multiplyExact(maxTokens - result.maxTokens(), outputRate));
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
            feedback.addAll(Clarification.generalGuides());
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
