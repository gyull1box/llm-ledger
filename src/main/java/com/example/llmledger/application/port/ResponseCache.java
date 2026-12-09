package com.example.llmledger.application.port;

import java.util.UUID;
import reactor.core.publisher.Mono;

public interface ResponseCache {
    Mono<String> find(Key key);

    Mono<Void> store(Key key, String response);

    record Key(UUID userId, String namespace, String model, String promptHash, String vector) {}
}
