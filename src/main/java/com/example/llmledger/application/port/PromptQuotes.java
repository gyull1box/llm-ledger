package com.example.llmledger.application.port;

import com.example.llmledger.domain.preflight.PromptQuote;
import java.util.UUID;
import reactor.core.publisher.Mono;

public interface PromptQuotes {
    Mono<Void> save(UUID userId, PromptQuote quote);

    default Mono<PromptQuote> find(UUID userId, UUID quoteId) {
        return Mono.empty();
    }
}

