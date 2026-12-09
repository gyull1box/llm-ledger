package com.example.llmledger.adapter.out.llm.provider;

import com.example.llmledger.application.port.LlmProviderAdapter;
import com.example.llmledger.domain.pricing.LlmProvider;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Flux;
import tools.jackson.databind.JsonNode;

@Component
public final class AnthropicProviderAdapter implements LlmProviderAdapter {
    private final WebClient client;
    private final ProviderSseClient sse;

    public AnthropicProviderAdapter(ProviderSseClient sse,
            @Value("${gateway.providers.anthropic-url}") String url,
            @Value("${gateway.providers.anthropic-live}") boolean live,
            @Value("${gateway.providers.anthropic-api-key}") String apiKey) {
        this.sse = sse;
        this.client = ProviderHttpClient.builder(provider(), url, live, apiKey).build();
    }

    @Override
    public LlmProvider provider() {
        return LlmProvider.ANTHROPIC;
    }

    @Override
    public Flux<StreamEvent> stream(Request request) {
        return Flux.defer(() -> {
            var body = new LinkedHashMap<String, Object>(Map.of("model", request.model(),
                "messages", request.input().messages().stream().filter(turn -> !turn.role().equals("system")).toList(),
                "max_tokens", request.maxOutputTokens(), "stream", true));
            String system = request.input().messages().stream().filter(turn -> turn.role().equals("system"))
                .map(turn -> turn.content()).collect(Collectors.joining("\n\n"));
            if (!system.isEmpty()) {
                body.put("system", system);
            }
            return sse.read(provider(), client.post().uri("/v1/messages")
                .contentType(MediaType.APPLICATION_JSON).bodyValue(body), new AnthropicDecoder());
        });
    }

    private static final class AnthropicDecoder extends ProviderSseClient.Decoder {
        private long uncachedInput;
        private long cacheWrites;
        private long cacheReads;
        private long output;

        @Override
        void decode(JsonNode frame, List<StreamEvent> events) {
            switch (frame.path("type").asString("")) {
                case "message_start" -> addUsage(frame.path("message").path("usage"), events);
                case "message_delta" -> addUsage(frame.path("usage"), events);
                case "content_block_start" -> addText(events, frame.path("content_block").path("text"));
                case "content_block_delta" -> {
                    var delta = frame.path("delta");
                    if (delta.path("type").asString("").equals("text_delta")) {
                        addText(events, delta.path("text"));
                    }
                }
                case "message_stop" -> completed = true;
                default -> { } // Ignore pings and unrelated content blocks.
            }
        }

        private void addUsage(JsonNode usage, List<StreamEvent> events) {
            if (usage.isObject()) {
                uncachedInput = usage.path("input_tokens").asLong(uncachedInput);
                cacheWrites = usage.path("cache_creation_input_tokens").asLong(cacheWrites);
                cacheReads = usage.path("cache_read_input_tokens").asLong(cacheReads);
                output = usage.path("output_tokens").asLong(output);
                events.add(new StreamEvent.Usage(Math.addExact(Math.addExact(uncachedInput, cacheWrites), cacheReads),
                    cacheReads, output));
            }
        }
    }
}

