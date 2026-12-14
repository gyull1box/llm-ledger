package com.example.llmledger.application.gateway;

import com.example.llmledger.application.port.PromptHistory;
import com.example.llmledger.application.port.PromptQuotes;
import com.example.llmledger.domain.preflight.FeedbackType;
import com.example.llmledger.domain.preflight.PromptQuote;
import com.example.llmledger.domain.preflight.PromptQuote.Estimate;
import com.example.llmledger.domain.preflight.PromptQuote.Feedback;
import com.example.llmledger.domain.preflight.PromptRules;
import java.util.ArrayList;
import java.util.Optional;
import java.util.UUID;
import org.springframework.ai.tokenizer.JTokkitTokenCountEstimator;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import reactor.core.publisher.Mono;

@Service
public final class PromptPreflight {
    private final PromptHistory history;
    private final PromptQuotes quotes;
    private final PromptRules rules = new PromptRules();
    private final JTokkitTokenCountEstimator tokenizer = new JTokkitTokenCountEstimator();

    private final ModelQuotePlanner planner;

    public PromptPreflight(PromptHistory history, PromptQuotes quotes) {
        this(history, quotes, null);
    }

    @Autowired
    public PromptPreflight(PromptHistory history, PromptQuotes quotes, ModelQuotePlanner planner) {
        this.planner = planner;
        this.history = history;
        this.quotes = quotes;
    }

    public Mono<PromptQuote> analyze(UUID userId, String prompt, int maxTokens) {
        return analyze(userId, prompt, maxTokens, null);
    }

    public Mono<PromptQuote> analyze(UUID userId, String prompt, int maxTokens, String model) {
        return Mono.defer(() -> {
            String masked;
            boolean sensitive;
            try (var session = new PiiMaskingSession(ChatInput.text(prompt))) {
                masked = session.maskedInput().messages().getFirst().content();
                sensitive = session.hasSensitiveData();
            }
            var enhanced = rules.analyze(masked, maxTokens);
            int originalInput = tokenizer.estimate(masked);
            var result = model != null && !model.equals("gateway") && enhanced.maxTokens() == maxTokens
                    && tokenizer.estimate(enhanced.prompt()) >= originalInput
                ? preferSaving(masked, maxTokens, originalInput, enhanced) : enhanced;
            int optimizedInput = tokenizer.estimate(result.prompt());
            int originalTotal = originalInput + maxTokens;
            int optimizedTotal = optimizedInput + result.maxTokens();
            var estimate = new Estimate(originalInput, optimizedInput, Math.max(0, originalInput - optimizedInput),
                originalTotal, optimizedTotal, Math.max(0, originalTotal - optimizedTotal));

            return history.findSimilar(userId, masked)
                .map(Optional::of)
                .defaultIfEmpty(Optional.empty())
                .flatMap(match -> {
                    var feedback = new ArrayList<>(result.feedback());
                    match.ifPresent(value -> feedback.add(new Feedback(FeedbackType.SIMILAR_HISTORY_WARNING,
                        "최근 캐시에 유사한 요청이 있습니다.", value.cacheId(), value.similarity())));
                    if (sensitive) {
                        feedback.add(new Feedback(FeedbackType.PII_MASKED_WARNING,
                            "민감정보를 감지해 미리보기에 마스킹을 적용했습니다."));
                    }
                    var quote = new PromptQuote(UUID.randomUUID(), masked, result.prompt(), maxTokens,
                        result.maxTokens(), result.quality(), estimate, feedback, null, null, null, null,
                        java.util.List.of(), sensitive ? masked : null,
                        sensitive ? PiiGuardService.fingerprint(prompt) : null, null);
                    var resultQuote = model == null || model.equals("gateway") ? quote : planner.addOptions(quote, model);
                    return quotes.save(userId, resultQuote).thenReturn(resultQuote);
                });
        });
    }

    private PromptRules.Result preferSaving(String masked, int maxTokens, int originalInput, PromptRules.Result enhanced) {
        var compact = rules.compact(masked, maxTokens);
        return tokenizer.estimate(compact.prompt()) < originalInput ? compact : enhanced;
    }
}

