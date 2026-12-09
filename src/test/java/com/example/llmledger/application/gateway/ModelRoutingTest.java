package com.example.llmledger.application.gateway;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.example.llmledger.adapter.out.llm.LocalEmbeddings;
import com.example.llmledger.adapter.out.llm.SpringAiModels;
import com.example.llmledger.application.gateway.ModelRouter.ModelUnavailable;
import com.example.llmledger.application.gateway.StreamingSettlement.Chunk;
import com.example.llmledger.application.port.CreditReservations;
import com.example.llmledger.application.port.ResponseCache;
import com.example.llmledger.domain.settlement.Settlement;
import com.example.llmledger.domain.settlement.Settlement.Hold;
import com.example.llmledger.domain.settlement.Settlement.Pricing;
import com.sun.net.httpserver.HttpServer;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.timelimiter.TimeLimiter;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

class ModelRoutingTest {
    @Test
    void routesHttp429ToFallbackAndBillsSubsequentCacheHitWithoutModelCalls() throws IOException {
        var calls = new AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            calls.incrementAndGet();
            String request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            boolean primary = request.contains("primary-mock");
            byte[] body = (primary ? """
                {"error":{"message":"Too many requests","type":"rate_limit_error"}}
                """ : """
                data: {"id":"chatcmpl-test","object":"chat.completion.chunk","created":17,"model":"fallback-mock","choices":[{"index":0,"delta":{"role":"assistant","content":"Hello"},"finish_reason":null}]}

                data: [DONE]

                """).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", primary ? "application/json" : "text/event-stream");
            exchange.sendResponseHeaders(primary ? 429 : 200, body.length);
            try (var output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
        server.start();
        try {
            String endpoint = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
            var models = new SpringAiModels(endpoint, "fixture-key", "primary-mock", "wiremock",
                endpoint, "fallback-mock", endpoint, "unused");
            var entries = new ArrayList<Settlement>();
            var reservations = new CreditReservations() {
                @Override
                public Mono<Decision> reserve(Hold hold) {
                    return Mono.just(Decision.ACCEPTED);
                }

                @Override
                public Mono<Void> settle(Settlement entry) {
                    return Mono.fromRunnable(() -> entries.add(entry));
                }
            };
            var stored = new AtomicReference<String>();
            var cache = new ResponseCache() {
                @Override
                public Mono<String> find(Key key) {
                    return Mono.justOrEmpty(stored.get());
                }

                @Override
                public Mono<Void> store(Key key, String response) {
                    return Mono.fromRunnable(() -> stored.set(response));
                }
            };
            var gateway = new Gateway(reservations, models,
                new LocalEmbeddings("hash", "unused", endpoint), cache,
                Duration.ofSeconds(3), Duration.ofSeconds(3));
            UUID user = UUID.randomUUID();
            for (int i = 0; i < 2; i++) {
                StepVerifier.create(gateway.stream(UUID.randomUUID(), user, "hash", "hello", 10))
                    .expectNext("Hello").expectComplete().verify(Duration.ofSeconds(8));
            }

            assertEquals(2, calls.get());
            assertEquals(33, entries.getFirst().hold().reservedCredits());
            assertEquals(Pricing.Source.FALLBACK, entries.getFirst().pricing().source());
            assertEquals(4, entries.getFirst().chargedCredits());
            assertEquals(Pricing.Source.CACHE, entries.getLast().pricing().source());
            assertEquals(2, entries.getLast().chargedCredits());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void timesOutThePrimaryAndDoesNotSwitchAfterText() {
        var timeout = TimeLimiter.of(Duration.ofMillis(750));
        var router = new ModelRouter(CircuitBreaker.ofDefaults("test"), timeout, timeout);
        var primary = new Pricing(Pricing.Source.PRIMARY, "test", "primary", 3);
        var fallback = new Pricing(Pricing.Source.FALLBACK, "test", "fallback", 2);

        StepVerifier.withVirtualTime(() -> router.route(Flux::never, primary,
                () -> Flux.just(new Chunk("fallback", 1)), fallback))
            .thenAwait(Duration.ofSeconds(1))
            .assertNext(chunk -> assertEquals(fallback, chunk.pricing()))
            .verifyComplete();

        StepVerifier.create(router.route(
                () -> Flux.just(new Chunk("primary", 1))
                    .concatWith(Flux.error(new ModelUnavailable("late failure", null))), primary,
                () -> Flux.error(new AssertionError("Cannot switch after output")), fallback))
            .assertNext(chunk -> assertEquals(primary, chunk.pricing()))
            .verifyErrorMessage("late failure");
    }
}
