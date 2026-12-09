package com.example.llmledger.adapter.out.llm.provider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.example.llmledger.domain.pricing.LlmProvider;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.http.HttpStatus;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

class ProviderHttpClientTest {
    private static final String KEY = "test-only-key";
    private static final String MOCK = "http://127.0.0.1:8089/mock";

    @ParameterizedTest
    @EnumSource(LlmProvider.class)
    void usesOnlyTheOfficialHostAndProviderHeaderInLiveMode(LlmProvider provider) {
        var request = capture(ProviderHttpClient.builder(provider, MOCK, true, KEY));
        String host = switch (provider) {
            case OPENAI -> "api.openai.com";
            case ANTHROPIC -> "api.anthropic.com";
            case GEMINI -> "generativelanguage.googleapis.com";
        };
        assertEquals("https://" + host + "/stream?alt=sse", request.url().toString());
        assertEquals(provider == LlmProvider.OPENAI ? "Bearer " + KEY : null,
            request.headers().getFirst("Authorization"));
        assertEquals(provider == LlmProvider.ANTHROPIC ? KEY : null, request.headers().getFirst("x-api-key"));
        assertEquals(provider == LlmProvider.GEMINI ? KEY : null, request.headers().getFirst("x-goog-api-key"));
        assertEquals(provider == LlmProvider.ANTHROPIC ? "2023-06-01" : null,
            request.headers().getFirst("anthropic-version"));
    }

    @ParameterizedTest
    @EnumSource(LlmProvider.class)
    void suppliedKeysNeverReachTheMockAndLiveRequiresAKey(LlmProvider provider) {
        var request = capture(ProviderHttpClient.builder(provider, MOCK, false, KEY));
        assertEquals(MOCK + "/stream?alt=sse", request.url().toString());
        assertFalse(request.headers().containsHeader("Authorization"));
        assertFalse(request.headers().containsHeader("x-api-key"));
        assertFalse(request.headers().containsHeader("x-goog-api-key"));
        assertThrows(IllegalArgumentException.class, () -> ProviderHttpClient.builder(provider, MOCK, true, ""));
    }

    private static ClientRequest capture(WebClient.Builder builder) {
        var captured = new AtomicReference<ClientRequest>();
        var client = builder.exchangeFunction(request -> {
            captured.set(request);
            return Mono.just(ClientResponse.create(HttpStatus.OK).build());
        }).build();
        StepVerifier.create(client.post().uri("/stream?alt=sse").retrieve().toBodilessEntity())
            .expectNextCount(1).expectComplete().verify(Duration.ofSeconds(5));
        return captured.get();
    }
}