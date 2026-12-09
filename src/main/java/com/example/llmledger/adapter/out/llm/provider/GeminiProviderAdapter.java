package com.example.llmledger.adapter.out.llm.provider;

import com.example.llmledger.application.port.LlmProviderAdapter;
import com.example.llmledger.domain.pricing.LlmProvider;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Flux;
import tools.jackson.databind.JsonNode;

@Component
public final class GeminiProviderAdapter implements LlmProviderAdapter {
    private final WebClient client;
    private final ProviderSseClient sse;

    public GeminiProviderAdapter(ProviderSseClient sse,
            @Value("${gateway.providers.gemini-url}") String url,
            @Value("${gateway.providers.gemini-live}") boolean live,
            @Value("${gateway.providers.gemini-api-key}") String apiKey) {
        this.sse = sse;
        this.client = ProviderHttpClient.builder(provider(), url, live, apiKey).build();
    }

    @Override
    public LlmProvider provider() {
        return LlmProvider.GEMINI;
    }

    @Override
    public Flux<StreamEvent> stream(Request request) {
        return Flux.defer(() -> {
            var system = request.input().messages().stream().filter(turn -> turn.role().equals("system"))
                .map(turn -> Map.of("text", turn.content())).toList();
            var contents = request.input().messages().stream().filter(turn -> !turn.role().equals("system"))
                .map(turn -> Map.of("role", turn.role().equals("assistant") ? "model" : turn.role(),
                    "parts", List.of(Map.of("text", turn.content())))).toList();
            var body = new LinkedHashMap<String, Object>(Map.of("contents", contents,
                "generationConfig", Map.of("maxOutputTokens", request.maxOutputTokens(), "candidateCount", 1)));
            if (!system.isEmpty()) {
                body.put("systemInstruction", Map.of("parts", system));
            }
            return sse.read(provider(), client.post().uri(uri -> uri
                    .path("/v1beta/models/{model}:streamGenerateContent").queryParam("alt", "sse").build(request.model()))
                .contentType(MediaType.APPLICATION_JSON).bodyValue(body), new GeminiDecoder());
        });
    }

    private static final class GeminiDecoder extends ProviderSseClient.Decoder {
        private long input;
        private long cached;
        private long candidates;
        private long thoughts;

        @Override
        void decode(JsonNode frame, List<StreamEvent> events) {
            var candidate = frame.path("candidates").path(0);
            for (var part : candidate.path("content").path("parts")) {
                if (!part.path("thought").asBoolean(false)) {
                    addText(events, part.path("text"));
                }
            }
            if (candidate.path("finishReason").isString() || frame.path("promptFeedback").path("blockReason").isString()) {
                completed = true;
            }
            var usage = frame.path("usageMetadata");
            if (usage.isObject()) {
                input = usage.path("promptTokenCount").asLong(input);
                cached = usage.path("cachedContentTokenCount").asLong(cached);
                candidates = usage.path("candidatesTokenCount").asLong(candidates);
                thoughts = usage.path("thoughtsTokenCount").asLong(thoughts);
                events.add(new StreamEvent.Usage(input, cached, Math.addExact(candidates, thoughts)));
            }
        }
    }
}

