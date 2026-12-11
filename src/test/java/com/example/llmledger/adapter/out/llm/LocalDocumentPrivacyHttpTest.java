package com.example.llmledger.adapter.out.llm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.llmledger.adapter.in.web.DocumentPrivacyController;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.ollama.api.OllamaApi;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import tools.jackson.databind.json.JsonMapper;

class LocalDocumentPrivacyHttpTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final AtomicReference<String> received = new AtomicReference<>();
    private HttpServer ollama;

    @AfterEach
    void stopFixture() {
        if (ollama != null) {
            ollama.stop(0);
        }
    }

    @Test
    void sendsOnlyMaskedTextAndReturnsAnExactReplacementWithNoStore() throws IOException {
        var client = client("""
            {"candidates":[{"text":"한빛소프트","kind":"COMPANY"},{"text":"18%","kind":"RARE_DETAIL"},{"text":"<PHONE_1>","kind":"PERSON"}]}
            """);
        var result = request(client, "한빛소프트에서 7년 일했고, 18% 성장했다. 010-1234-5678 sk-live-9876543210")
            .expectStatus().isOk()
            .expectHeader().valueEquals("Cache-Control", "no-store")
            .expectBody(DocumentPrivacyController.Preview.class).returnResult().getResponseBody();
        assertEquals("가상회사1에서 7년 일했고, 18% 성장했다. <PHONE_1> <API_KEY_1>", result.text());

        var payload = JSON.readTree(received.get());
        assertEquals("qwen2.5:7b", payload.path("model").asString());
        assertTrue(payload.path("stream").asBoolean());
        assertEquals("candidates", payload.path("format").path("required").get(0).asString());
        assertEquals("한빛소프트에서 7년 일했고, 18% 성장했다. <PHONE_1> <API_KEY_1>",
            payload.path("messages").get(1).path("content").asString());
        assertFalse(received.get().contains("010-1234-5678"));
        assertFalse(received.get().contains("sk-live-9876543210"));
    }

    @Test
    void invalidModelOutputReturnsUnavailable() throws IOException {
        var client = client("not JSON");
        request(client, "전환율이 18% 증가했다.").expectStatus().isEqualTo(503);
    }

    private WebTestClient client(String content) throws IOException {
        byte[] frame = (JSON.writeValueAsString(Map.of(
            "model", "qwen2.5:7b", "done", true, "done_reason", "stop",
            "message", Map.of("role", "assistant", "content", content))) + "\n").getBytes(StandardCharsets.UTF_8);
        ollama = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        ollama.createContext("/api/chat", exchange -> {
            try (exchange) {
                received.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                exchange.getResponseHeaders().set("Content-Type", "application/x-ndjson");
                exchange.sendResponseHeaders(200, frame.length);
                exchange.getResponseBody().write(frame);
            }
        });
        ollama.start();
        var api = OllamaApi.builder().baseUrl("http://127.0.0.1:" + ollama.getAddress().getPort()).build();
        return WebTestClient.bindToController(new DocumentPrivacyController(new LocalDocumentPrivacyModel("qwen2.5:7b", api)))
            .configureClient().responseTimeout(Duration.ofSeconds(10)).build();
    }

    private static WebTestClient.ResponseSpec request(WebTestClient client, String text) {
        return client.post().uri("/v1/chat/privacy/document-preview")
            .header("X-User-Id", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .bodyValue(new DocumentPrivacyController.Draft(text)).exchange();
    }
}
