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
import reactor.core.publisher.Mono;

@Service
public final class PromptPreflight {
    private final PromptHistory history;
    private final PromptQuotes quotes;

    private final ModelQuotePlanner planner;

    public PromptPreflight(PromptHistory history, PromptQuotes quotes, ModelQuotePlanner planner) {
        this.planner = planner;
        this.history = history;
        this.quotes = quotes;
    }

    public Mono<PromptQuote> analyze(UUID userId, String prompt, int maxTokens) {
        return analyze(userId, prompt, maxTokens, null);
    }

    public Mono<PromptQuote> analyze(UUID userId, String prompt, int maxTokens, String model) {
        return analyze(userId, prompt, maxTokens, model, false);
    }

    public Mono<PromptQuote> analyze(UUID userId, String prompt, int maxTokens, String model, boolean compiler) {
        return Mono.defer(() -> {
            String fingerprint = PiiGuardService.fingerprint(prompt);
            var proposal = compiler ? planner.compiledCandidate(model, prompt, maxTokens)
                : Mono.fromSupplier(() -> PromptOptimization.propose(prompt, maxTokens));
            return proposal.flatMap(proposed -> save(userId, model, maxTokens, fingerprint, proposed));
        });
    }

    private Mono<PromptQuote> save(UUID userId, String model, int maxTokens, String fingerprint,
                                   PromptOptimization.Candidate proposed) {
        String masked = proposed.original();
        boolean sensitive = proposed.result().feedback().stream().anyMatch(item -> item.type() == FeedbackType.PII_MASKED_WARNING);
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
                var quote = new PromptQuote(UUID.randomUUID(), masked, result.prompt(), maxTokens,
                    result.maxTokens(), result.quality(), candidate.estimate(), feedback, null, null, null, null,
                    java.util.List.of(), sensitive ? masked : null,
                    sensitive ? fingerprint : null, null);
                var resultQuote = priced == null ? quote : planner.addOptions(quote, priced);
                return quotes.save(userId, resultQuote).thenReturn(resultQuote);
            });
    }

}

