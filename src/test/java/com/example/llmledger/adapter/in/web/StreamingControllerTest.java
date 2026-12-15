package com.example.llmledger.adapter.in.web;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.example.llmledger.application.port.CreditReservations;
import com.example.llmledger.application.gateway.Gateway;
import com.example.llmledger.adapter.out.llm.SpringAiModels;
import com.example.llmledger.adapter.out.llm.LocalEmbeddings;
import com.example.llmledger.adapter.out.postgres.SemanticCache;
import com.example.llmledger.domain.settlement.Settlement;
import com.example.llmledger.domain.settlement.Settlement.Hold;
import java.util.UUID;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import com.example.llmledger.application.gateway.ModelQuotePlanner;
import com.example.llmledger.application.gateway.ModelPricingRegistry;
import com.example.llmledger.application.gateway.ModelPricingProperties;
import com.example.llmledger.domain.preflight.PromptCompilation.Compilation;
import com.example.llmledger.domain.pricing.LlmProvider;
import com.example.llmledger.domain.pricing.ModelTariff;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;

class StreamingControllerTest {
    private final ModelPricingRegistry prices = new ModelPricingRegistry(new ModelPricingProperties("test", List.of(
        new ModelTariff("gpt-4o", LlmProvider.OPENAI, 2500, 10000, 1250))));

    @Test
    void approvalUsesTheSameMaskedPlanAndDoesNotCompileAgain() {
        var calls = new AtomicInteger();
        var planner = new ModelQuotePlanner(prices, masked -> {
            assertEquals("연락처 [PII_PHONE]으로 문의 절차 안내문 작성해줘", masked);
            calls.incrementAndGet();
            return Mono.just(new Compilation("COMPLETED", "문의 절차 안내", List.of("MODE_2", "보안 검사"),
                List.of(), "# Role\n상담 담당자\n# Task\n문의 절차 안내\n# Constraints\n- 연락처 [PII_PHONE] 포함"));
        });
        var gateway = new Gateway(new CreditReservations() {
            public Mono<Decision> reserve(Hold hold) { return Mono.just(Decision.INSUFFICIENT); }
            public Mono<Void> settle(Settlement settlement) { return Mono.error(new AssertionError()); }
        }, new SpringAiModels("http://127.0.0.1:8089/v1", "fixture-key", "primary-mock", "wiremock",
            "http://127.0.0.1:8089/v1", "fallback-mock", "http://127.0.0.1:11434", "qwen2.5:0.5b"),
            null, null, Duration.ofSeconds(1), Duration.ofSeconds(1));
        var client = WebTestClient.bindToController(new StreamingController(gateway, null, null, planner)).build();
        String requestId = UUID.randomUUID().toString();
        String userId = UUID.randomUUID().toString();
        String request = """
            {"model":"gateway","messages":[{"role":"user","content":"연락처 02-000-0000으로 문의 절차 안내문 작성해줘"}],"max_tokens":800,"stream":true}
            """;
        var result = completion(client, userId, requestId, request)
            .header("X-Review-Only", "true").header("X-Optimize-Reviewed", "true")
            .exchange().expectStatus().isEqualTo(428)
            .expectBody(StreamingController.CompletionReview.class).returnResult().getResponseBody();
        assertEquals("[PII_PHONE]", result.displayTags().get("<PHONE_1>"));
        completion(client, userId, requestId, request).header("X-Optimize-Reviewed", "true")
            .header("X-Privacy-Approval", result.review().approvalId())
            .exchange().expectStatus().isEqualTo(402);
        assertEquals(1, calls.get());
    }

    @Test
    void checksPrivacyAndCreditsBeforeSseIsCommitted() {
        var reservations = new CreditReservations() {
            @Override
            public Mono<Decision> reserve(Hold hold) {
                return Mono.just(Decision.INSUFFICIENT);
            }

            @Override
            public Mono<Void> settle(Settlement settlement) {
                return Mono.error(new AssertionError("A rejected reservation cannot be settled"));
            }
        };
        var endpoint = "http://127.0.0.1:8089/v1";
        var models = new SpringAiModels(endpoint, "fixture-key", "primary-mock", "wiremock",
            endpoint, "fallback-mock", "http://127.0.0.1:11434", "qwen2.5:0.5b");
        var gateway = new Gateway(reservations, models,
            new LocalEmbeddings("hash", "nomic-embed-text", "http://127.0.0.1:11434"),
            new SemanticCache(null), Duration.ofMillis(750), Duration.ofSeconds(10));
        var client = WebTestClient.bindToController(
            new StreamingController(gateway, null, null, new ModelQuotePlanner(prices))).build();

        client.post().uri("/v1/chat/completions")
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .header("X-User-Id", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .accept(MediaType.TEXT_EVENT_STREAM)
            .bodyValue("""
                {"model":"gateway","messages":[{"role":"user","content":"hello"}],"max_tokens":800,"stream":true}
                """)
            .exchange().expectStatus().isEqualTo(402);

        String requestId = UUID.randomUUID().toString();
        String userId = UUID.randomUUID().toString();
        String request = """
            {"model":"gateway","messages":[{"role":"user","content":"고객명: 예시인, 결제 125000원, 날짜 2026-12-11"}],"max_tokens":800,"stream":true}
            """;
        var review = completion(client, userId, requestId, request)
            .exchange().expectStatus().isEqualTo(428)
            .expectHeader().valueEquals("Cache-Control", "no-store")
            .expectBody(StreamingController.PrivacyResponse.class).returnResult().getResponseBody();
        assertEquals("고객명: <NAME_1>, 결제 125000원, 날짜 2026-12-11",
            review.review().maskedInput().messages().getFirst().content());
        assertEquals(1, review.review().suggestions().size());

        completion(client, userId, UUID.randomUUID().toString(), request)
            .header("X-Privacy-Approval", review.review().approvalId())
            .exchange().expectStatus().isEqualTo(428);
        completion(client, userId, requestId, request.replace("예시인", "가상인"))
            .header("X-Privacy-Approval", review.review().approvalId())
            .exchange().expectStatus().isEqualTo(428);
        completion(client, userId, requestId, request)
            .header("X-Privacy-Approval", review.review().approvalId())
            .exchange().expectStatus().isEqualTo(402);
    }

    @Test
    void legacyStreamReturnsReviewBeforeInvokingGateway() {
        var client = WebTestClient.bindToController(
            new StreamingController(null, null, null, new ModelQuotePlanner(prices))).build();
        var review = client.post().uri("/api/v1/chat/stream")
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .header("X-User-Id", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .accept(MediaType.TEXT_EVENT_STREAM)
            .bodyValue("""
                {"prompt":"연락처 test@example.org, 현황 150건","maxTokens":800}
                """)
            .exchange().expectStatus().isEqualTo(428)
            .expectBody(StreamingController.PrivacyResponse.class).returnResult().getResponseBody();
        assertEquals("연락처 <EMAIL_1>, 현황 150건",
            review.review().maskedInput().messages().getFirst().content());
    }

    private static WebTestClient.RequestHeadersSpec<?> completion(WebTestClient client, String userId, String requestId,
                                                                  String request) {
        return client.post().uri("/v1/chat/completions")
            .header("Idempotency-Key", requestId)
            .header("X-User-Id", userId)
            .contentType(MediaType.APPLICATION_JSON)
            .accept(MediaType.TEXT_EVENT_STREAM)
            .bodyValue(request);
    }
}
