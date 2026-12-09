package com.example.llmledger.adapter.out.llm.provider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.llmledger.application.gateway.ChatInput;
import com.example.llmledger.application.gateway.ModelRouter.ModelUnavailable;
import com.example.llmledger.application.port.LlmProviderAdapter;
import com.example.llmledger.application.port.LlmProviderAdapter.StreamEvent;
import com.example.llmledger.domain.pricing.LlmProvider;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.test.StepVerifier;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class ProviderAdaptersTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Duration TIMEOUT = Duration.ofSeconds(12);
    private static final ChatInput INPUT = new ChatInput(List.of(new ChatInput.Turn("system", "Use short text"),
        new ChatInput.Turn("assistant", "Ready"), new ChatInput.Turn("user", "Say hello")));

    @ParameterizedTest
    @EnumSource(LlmProvider.class)
    void sendsProviderRequestAndParsesLocalFixture(LlmProvider provider) throws IOException {
        var fixture = fixture(provider);
        String model = model(provider);
        String path = switch (provider) {
            case OPENAI, ANTHROPIC -> fixture.path("request").path("urlPath").asString();
            case GEMINI -> "/gemini/v1beta/models/" + model + ":streamGenerateContent";
        };
        var received = new AtomicReference<Captured>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            received.set(new Captured(exchange.getRequestURI(), exchange.getRequestMethod(),
                exchange.getRequestHeaders().getFirst("anthropic-version"),
                JSON.readTree(exchange.getRequestBody().readAllBytes())));
            var response = fixture.path("response");
            send(exchange, path.equals(exchange.getRequestURI().getPath()) ? 200 : 404,
                "text/event-stream", response.path("body").asString());
        });
        server.start();
        try {
            StepVerifier.create(adapter(provider, server).stream(new LlmProviderAdapter.Request(model, INPUT, 32))
                    .collectList())
                .assertNext(events -> {
                    assertEquals(List.of(provider.code(), " local"), events.stream()
                        .filter(StreamEvent.Text.class::isInstance).map(StreamEvent.Text.class::cast)
                        .map(StreamEvent.Text::value).toList());
                    var usage = events.stream().filter(StreamEvent.Usage.class::isInstance)
                        .map(StreamEvent.Usage.class::cast).toList();
                    switch (provider) {
                        case OPENAI -> assertEquals(List.of(new StreamEvent.Usage(12, 2, 4)), usage);
                        case ANTHROPIC -> assertEquals(List.of(
                            new StreamEvent.Usage(15, 3, 1), new StreamEvent.Usage(15, 3, 4)), usage);
                        case GEMINI -> assertEquals(List.of(new StreamEvent.Usage(20, 6, 5)), usage);
                    }
                }).expectComplete().verify(TIMEOUT);
            var request = received.get();
            var body = request.body();
            assertEquals("POST", request.method());
            assertEquals(path, request.uri().getPath());
            switch (provider) {
                case OPENAI -> {
                    assertEquals(model, body.path("model").asString());
                    assertEquals("system", body.path("messages").path(0).path("role").asString());
                    assertTrue(body.path("stream_options").path("include_usage").asBoolean());
                    assertEquals(32, body.path("max_completion_tokens").asInt());
                }
                case ANTHROPIC -> {
                    assertEquals("2023-06-01", request.anthropicVersion());
                    assertEquals(model, body.path("model").asString());
                    assertEquals("Use short text", body.path("system").asString());
                    assertEquals("assistant", body.path("messages").path(0).path("role").asString());
                    assertTrue(body.path("stream").asBoolean());
                    assertEquals(32, body.path("max_tokens").asInt());
                }
                case GEMINI -> {
                    assertEquals("alt=sse", request.uri().getQuery());
                    assertEquals("model", body.path("contents").path(0).path("role").asString());
                    assertEquals("Use short text", body.path("systemInstruction").path("parts").path(0).path("text").asString());
                    assertEquals(32, body.path("generationConfig").path("maxOutputTokens").asInt());
                }
            }
        } finally {
            server.stop(0);
        }
    }

    @ParameterizedTest
    @EnumSource(LlmProvider.class)
    void onlyAvailabilityStatusesAreEligibleForFallback(LlmProvider provider) throws IOException {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var status = new AtomicReference<>(429);
        server.createContext("/", exchange -> {
            exchange.getRequestBody().readAllBytes();
            send(exchange, status.get(), "application/json", "{}");
        });
        server.start();
        try {
            var adapter = adapter(provider, server);
            var request = new LlmProviderAdapter.Request(model(provider), INPUT, 32);
            StepVerifier.create(adapter.stream(request)).expectError(ModelUnavailable.class).verify(TIMEOUT);
            status.set(503);
            StepVerifier.create(adapter.stream(request)).expectError(ModelUnavailable.class).verify(TIMEOUT);
            status.set(400);
            StepVerifier.create(adapter.stream(request)).expectError(WebClientResponseException.BadRequest.class).verify(TIMEOUT);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void surfacesInBandAvailabilityFailureAndPrematureEndAfterPartialOutput() throws IOException {
        String partial = "data: {\"choices\":[{\"delta\":{\"content\":\"partial\"}}]}\n\n";
        var frame = new AtomicReference<>(partial + "data: {\"error\":{\"type\":\"overloaded_error\"}}\n\n");
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            exchange.getRequestBody().readAllBytes();
            send(exchange, 200, "text/event-stream", frame.get());
        });
        server.start();
        try {
            var adapter = adapter(LlmProvider.OPENAI, server);
            var request = new LlmProviderAdapter.Request("gpt-4o", INPUT, 32);
            StepVerifier.create(adapter.stream(request)).expectNext(new StreamEvent.Text("partial"))
                .expectErrorMessage("openai stream unavailable").verify(TIMEOUT);
            frame.set(partial);
            StepVerifier.create(adapter.stream(request)).expectNext(new StreamEvent.Text("partial"))
                .expectErrorMessage("openai SSE stream ended before completion").verify(TIMEOUT);
        } finally {
            server.stop(0);
        }
    }

    private static LlmProviderAdapter adapter(LlmProvider provider, HttpServer server) {
        String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/" + provider.code();
        var transport = new ProviderSseClient();
        return switch (provider) {
            case OPENAI -> new OpenAiProviderAdapter(transport, url, false, "unused-local-test-key");
            case ANTHROPIC -> new AnthropicProviderAdapter(transport, url, false, "unused-local-test-key");
            case GEMINI -> new GeminiProviderAdapter(transport, url, false, "unused-local-test-key");
        };
    }

    private static String model(LlmProvider provider) {
        return switch (provider) {
            case OPENAI -> "gpt-4o";
            case ANTHROPIC -> "claude-3-7-sonnet";
            case GEMINI -> "gemini-2.5-pro";
        };
    }

    private static JsonNode fixture(LlmProvider provider) throws IOException {
        return JSON.readTree(Files.readString(Path.of("infra/wiremock/mappings/" + provider.code() + "-adapter-sse.json")));
    }

    private static void send(com.sun.net.httpserver.HttpExchange exchange, int status, String type, String body)
            throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", type);
        exchange.sendResponseHeaders(status, bytes.length);
        try (var response = exchange.getResponseBody()) {
            response.write(bytes);
        }
    }

    private record Captured(URI uri, String method, String anthropicVersion, JsonNode body) {}
}
