package com.example.llmledger.application.gateway;

import com.example.llmledger.application.port.PromptHistory;
import com.example.llmledger.application.port.PromptQuotes;
import com.example.llmledger.domain.preflight.FeedbackType;
import com.example.llmledger.domain.preflight.PromptQuote;
import com.example.llmledger.domain.preflight.PromptQuote.Feedback;
import java.util.ArrayList;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import reactor.core.publisher.Mono;

@Service
public final class PromptPreflight {
    private final PromptHistory history;
    private final PromptQuotes quotes;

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
            var proposed = PromptOptimization.propose(masked, maxTokens);
            var priced = model == null || model.equals("gateway") ? null : planner.price(model, proposed);
            var candidate = priced == null ? proposed.atUniformRate() : priced.candidate();
            var result = candidate.result();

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
                        result.maxTokens(), result.quality(), candidate.estimate(), feedback, null, null, null, null,
                        java.util.List.of(), sensitive ? masked : null,
                        sensitive ? PiiGuardService.fingerprint(prompt) : null, null);
                    var resultQuote = priced == null ? quote : planner.addOptions(quote, priced);
                    return quotes.save(userId, resultQuote).thenReturn(resultQuote);
                });
        });
    }

}

