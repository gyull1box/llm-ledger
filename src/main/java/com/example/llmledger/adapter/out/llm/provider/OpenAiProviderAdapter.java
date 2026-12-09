package com.example.llmledger.adapter.out.llm.provider;

import com.example.llmledger.application.port.LlmProviderAdapter;
import com.example.llmledger.domain.pricing.LlmProvider;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Flux;
import tools.jackson.databind.JsonNode;

@Component
public final class OpenAiProviderAdapter implements LlmProviderAdapter {
    private final WebClient client;
    private final ProviderSseClient sse;

    public OpenAiProviderAdapter(ProviderSseClient sse,
            @Value("${gateway.providers.openai-url}") String url,
            @Value("${gateway.providers.openai-live}") boolean live,
            @Value("${gateway.providers.openai-api-key}") String apiKey) {
        this.sse = sse;
        this.client = ProviderHttpClient.builder(provider(), url, live, apiKey).build();
    }

    @Override
    public LlmProvider provider() {
        return LlmProvider.OPENAI;
    }

    @Override
    public Flux<StreamEvent> stream(Request request) {
        return Flux.defer(() -> sse.read(provider(), client.post().uri("/v1/chat/completions")
            .contentType(MediaType.APPLICATION_JSON)
            .bodyValue(Map.of("model", request.model(), "messages", request.input().messages(),
                "max_completion_tokens", request.maxOutputTokens(), "stream", true,
                "stream_options", Map.of("include_usage", true))), new OpenAiDecoder()));
    }

    private static final class OpenAiDecoder extends ProviderSseClient.Decoder {
        @Override
        void decode(JsonNode frame, List<StreamEvent> events) {
            addText(events, frame.path("choices").path(0).path("delta").path("content"));
            var usage = frame.path("usage");
            if (usage.isObject()) {
                events.add(new StreamEvent.Usage(usage.path("prompt_tokens").asLong(0),
                    usage.path("prompt_tokens_details").path("cached_tokens").asLong(0),
                    usage.path("completion_tokens").asLong(0)));
            }
        }
    }
}

