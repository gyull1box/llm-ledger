package com.example.llmledger.application.port;

import com.example.llmledger.application.gateway.ChatInput;
import com.example.llmledger.domain.pricing.LlmProvider;
import reactor.core.publisher.Flux;

public interface LlmProviderAdapter {
    LlmProvider provider();

    Flux<StreamEvent> stream(Request request);

    record Request(String model, ChatInput input, int maxOutputTokens) {}

    public sealed interface StreamEvent {
        record Text(String value) implements StreamEvent {}

        // Cumulative provider counters, not per-chunk increments. Input includes cached input.
        record Usage(long inputTokens, long cachedInputTokens, long outputTokens) implements StreamEvent {
            public Usage {
                if (inputTokens < 0 || cachedInputTokens < 0 || cachedInputTokens > inputTokens || outputTokens < 0) {
                    throw new IllegalArgumentException("Invalid provider token usage");
                }
            }
        }
    }
}

