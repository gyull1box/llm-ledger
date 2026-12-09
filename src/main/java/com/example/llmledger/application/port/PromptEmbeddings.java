package com.example.llmledger.application.port;

import reactor.core.publisher.Mono;

public interface PromptEmbeddings {
    String modelId();

    Mono<String> vector(String prompt);
}
