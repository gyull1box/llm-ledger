package com.example.llmledger.application.port;

import java.util.UUID;
import reactor.core.publisher.Mono;

public interface PromptHistory {
    Mono<Match> findSimilar(UUID userId, String prompt);

    record Match(long cacheId, double similarity) {}
}

