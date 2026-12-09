package com.example.llmledger.application.port;

import com.example.llmledger.application.gateway.StreamingSettlement.Chunk;
import com.example.llmledger.application.gateway.ChatInput;
import com.example.llmledger.domain.settlement.Settlement.Pricing;
import reactor.core.publisher.Flux;

public interface ModelStreams {
    Pricing primaryPricing();

    Pricing fallbackPricing();

    Flux<Chunk> primary(ChatInput prompt, int maxTokens);

    Flux<Chunk> fallback(ChatInput prompt, int maxTokens);

    int count(String text);
}
