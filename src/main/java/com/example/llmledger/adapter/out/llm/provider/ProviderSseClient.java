package com.example.llmledger.adapter.out.llm.provider;

import com.example.llmledger.application.gateway.ModelRouter.ModelUnavailable;
import com.example.llmledger.application.port.LlmProviderAdapter.StreamEvent;
import com.example.llmledger.domain.pricing.LlmProvider;
import java.util.ArrayList;
import java.util.List;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.core.publisher.Flux;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
public final class ProviderSseClient {
    private static final ParameterizedTypeReference<ServerSentEvent<String>> SSE = new ParameterizedTypeReference<>() {};
    private final JsonMapper json = JsonMapper.builder().build();

    Flux<StreamEvent> read(LlmProvider provider, WebClient.RequestHeadersSpec<?> request, Decoder decoder) {
        return request.accept(MediaType.TEXT_EVENT_STREAM).retrieve().bodyToFlux(SSE)
            .onErrorMap(ProviderSseClient::transientHttp, error -> unavailable(provider, error))
            .concatMapIterable(event -> {
                String data = event.data();
                if (data == null || data.isBlank()) {
                    return List.of();
                }
                if (data.strip().equals("[DONE]") && provider == LlmProvider.OPENAI) {
                    decoder.completed = true;
                    return List.of();
                }
                var frame = json.readTree(data);
                var error = frame.path("error");
                if (!error.isMissingNode() && !error.isNull()) {
                    int code = error.path("code").asInt(-1);
                    String type = error.path("type").asString("");
                    String status = error.path("status").asString("");
                    if (code == 429 || code >= 500 || type.equals("overloaded_error") || type.equals("api_error")
                            || type.equals("rate_limit_error") || type.equals("server_error") || status.equals("RESOURCE_EXHAUSTED")
                            || status.equals("UNAVAILABLE") || status.equals("INTERNAL") || status.equals("DEADLINE_EXCEEDED")) {
                        throw unavailable(provider, null);
                    }
                    throw new IllegalStateException(provider.code() + " returned an SSE error");
                }
                var events = new ArrayList<StreamEvent>();
                decoder.decode(frame, events);
                return events;
            })
            .concatWith(Flux.defer(() -> decoder.completed
                ? Flux.empty()
                : Flux.error(new ModelUnavailable(provider.code() + " SSE stream ended before completion", null))));
    }

    private static ModelUnavailable unavailable(LlmProvider provider, Throwable error) {
        return new ModelUnavailable(provider.code() + " stream unavailable", error);
    }

    private static boolean transientHttp(Throwable error) {
        return error instanceof WebClientRequestException
            || error instanceof WebClientResponseException response
                && (response.getStatusCode().value() == 429 || response.getStatusCode().is5xxServerError());
    }

    abstract static class Decoder {
        boolean completed;

        abstract void decode(JsonNode frame, List<StreamEvent> events);

        static void addText(List<StreamEvent> events, JsonNode node) {
            if (node.isString() && !node.asString().isEmpty()) {
                events.add(new StreamEvent.Text(node.asString()));
            }
        }
    }
}

