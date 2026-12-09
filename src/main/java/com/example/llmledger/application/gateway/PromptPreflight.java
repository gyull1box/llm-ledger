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
            var result = rules.analyze(prompt, maxTokens);
            int originalInput = tokenizer.estimate(prompt);
            int optimizedInput = tokenizer.estimate(result.prompt());
            int originalTotal = originalInput + maxTokens;
            int optimizedTotal = optimizedInput + result.maxTokens();
            var estimate = new Estimate(originalInput, optimizedInput, Math.max(0, originalInput - optimizedInput),
                originalTotal, optimizedTotal, Math.max(0, originalTotal - optimizedTotal));

            return history.findSimilar(userId, prompt)
                .map(Optional::of)
                .defaultIfEmpty(Optional.empty())
                .flatMap(match -> {
                    var feedback = new ArrayList<>(result.feedback());
                    match.ifPresent(value -> feedback.add(new Feedback(FeedbackType.SIMILAR_HISTORY_WARNING,
                        "최근 캐시에 유사한 요청이 있습니다.", value.cacheId(), value.similarity())));
                    var quote = new PromptQuote(UUID.randomUUID(), prompt, result.prompt(), maxTokens,
                        result.maxTokens(), result.quality(), estimate, feedback);
                    var resultQuote = model == null || model.equals("gateway") ? quote : planner.addOptions(quote, model);
                    return quotes.save(userId, resultQuote).thenReturn(resultQuote);
                });
        });
    }
}

