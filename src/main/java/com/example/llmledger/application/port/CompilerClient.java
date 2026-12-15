package com.example.llmledger.application.port;

import com.example.llmledger.domain.preflight.PromptCompilation.Compilation;
import reactor.core.publisher.Mono;

@FunctionalInterface
public interface CompilerClient {
    /** Receives only the publicly masked prompt. An empty publisher indicates unavailable configuration. */
    Mono<Compilation> compile(String masked);
}
