package com.example.llmledger.application.gateway;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.llmledger.adapter.in.web.PromptAnalysisController;
import com.example.llmledger.adapter.in.web.StreamingController;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import com.example.llmledger.adapter.out.redis.RedisPromptQuotes;
import com.example.llmledger.application.port.CreditReservations;
import com.example.llmledger.application.port.LlmProviderAdapter;
import com.example.llmledger.application.port.PromptQuotes;
import com.example.llmledger.application.port.ResponseCache;
import com.example.llmledger.domain.preflight.PromptQuote;
import com.example.llmledger.domain.preflight.RoutingOption.Id;
import com.example.llmledger.domain.preflight.TaskComplexity;
import com.example.llmledger.domain.pricing.LlmProvider;
import com.example.llmledger.domain.pricing.ModelTariff;
import com.example.llmledger.domain.settlement.Settlement;
import com.example.llmledger.domain.settlement.Settlement.Hold;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import tools.jackson.databind.json.JsonMapper;

class SelectedCompletionTest {
    private static final String SONNET = "claude-3-7-sonnet";
    private static final String HAIKU = "claude-3-5-haiku";
    private static final Duration TIMEOUT = Duration.ofSeconds(5);
    private final UUID user = UUID.randomUUID();
    private final List<LlmProviderAdapter.Request> calls = new ArrayList<>();
    private final List<Settlement> settlements = new ArrayList<>();
    private final List<Hold> holds = new ArrayList<>();
    private final JsonMapper json = JsonMapper.builder().build();
    private final Map<UUID, String> persisted = new HashMap<>();
    private final PromptQuotes quotes = new PromptQuotes() {
        @Override
        public Mono<Void> save(UUID userId, PromptQuote quote) {
            return Mono.fromRunnable(() -> persisted.put(quote.quoteId(),
                json.writeValueAsString(new RedisPromptQuotes.OwnedQuote(userId, quote))));
        }

        @Override
        public Mono<PromptQuote> find(UUID userId, UUID quoteId) {
            return Mono.justOrEmpty(persisted.get(quoteId))
                .map(value -> json.readValue(value, RedisPromptQuotes.OwnedQuote.class))
                .filter(stored -> stored.userId().equals(userId)).map(RedisPromptQuotes.OwnedQuote::quote);
        }
    };
    private final CreditReservations reservations = new CreditReservations() {
        @Override
        public Mono<Decision> reserve(Hold hold) {
            return Mono.fromSupplier(() -> {
                holds.add(hold);
                return Decision.ACCEPTED;
            });
        }

        @Override
        public Mono<Void> settle(Settlement settlement) {
            return Mono.fromRunnable(() -> settlements.add(settlement));
        }
    };
    private final ModelPricingRegistry prices = new ModelPricingRegistry(new ModelPricingProperties("test", List.of(
        new ModelTariff(SONNET, LlmProvider.ANTHROPIC, 3, 9, 2), new ModelTariff(HAIKU, LlmProvider.ANTHROPIC, 1, 2, 0))));
    private final ModelQuotePlanner planner = new ModelQuotePlanner(prices);
    private final PromptPreflight preflight = new PromptPreflight((id, text) -> Mono.empty(), quotes, planner);

    @Test
    void lowComplexitySelectionUsesStoredOptimizedPlanAndDeclineUsesOriginal() {
        var execution = execution(false);
        String prompt = "안녕하세요. 회의록을 요약해줘. 팀은 회의 자료를 읽었습니다. 팀은 회의 자료를 읽었습니다. 감사합니다.";
        var selected = preflight.analyze(user, prompt, 800, SONNET).flatMap(quote -> {
            assertEquals(TaskComplexity.LOW, quote.complexity());
            assertEquals(Id.OPT_1_MODEL_AND_PROMPT, quote.recommendedOptionId());
            assertTrue(persisted.get(quote.quoteId()).contains("\"optionId\":\"OPT_1_MODEL_AND_PROMPT\""));
            return execution.resolve(command(quote, Id.OPT_1_MODEL_AND_PROMPT, true));
        }).flatMapMany(CompletionExecution.Run::output);
        StepVerifier.create(selected).expectNext("hello").expectComplete().verify(TIMEOUT);

        var declined = preflight.analyze(user, prompt, 800, SONNET)
            .flatMap(quote -> execution.resolve(command(quote, null, false))).flatMapMany(CompletionExecution.Run::output);
        StepVerifier.create(declined).expectNext("hello").expectComplete().verify(TIMEOUT);

        assertEquals(HAIKU, calls.getFirst().model());
        assertFalse(calls.getFirst().input().messages().getFirst().content().contains("안녕하세요"));
        assertEquals("ACCEPTED", holds.getFirst().optimization().status());
        assertEquals(7L, settlements.getFirst().chargedCredits());
        assertTrue(settlements.getFirst().modelCharge().savedCredits() > 0);
        assertEquals(SONNET, calls.getLast().model());
        assertEquals(prompt, calls.getLast().input().messages().getFirst().content());
        assertEquals("REJECTED", holds.getLast().optimization().status());
        assertEquals(28L, settlements.getLast().chargedCredits());
        assertEquals(0L, settlements.getLast().modelCharge().savedCredits());
    }

    @Test
    void highComplexityCannotSelectDowngradeAndPartialStreamUsesOnlyVisibleOutput() {
        var execution = execution(true);
        var action = preflight.analyze(user, "아키텍처 코드 리뷰와 데이터 정합성 검토를 수행해줘.", 100, SONNET)
            .flatMap(quote -> {
                assertEquals(TaskComplexity.HIGH, quote.complexity());
                assertEquals(Id.OPT_2_PROMPT_ONLY, quote.recommendedOptionId());
                return execution.resolve(command(quote, Id.OPT_1_MODEL_AND_PROMPT, null))
                    .flatMap(run -> Mono.<CompletionExecution.Run>error(new AssertionError("Disabled option resolved")))
                    .onErrorResume(CompletionExecution.InvalidSelection.class,
                        error -> execution.resolve(command(quote, Id.OPT_2_PROMPT_ONLY, null)));
            }).flatMapMany(CompletionExecution.Run::output);
        StepVerifier.create(action).expectNext("hello").thenCancel().verify(TIMEOUT);

        assertEquals(SONNET, calls.getFirst().model());
        assertEquals(9L, settlements.getFirst().chargedCredits());
        assertEquals("CANCELLED", settlements.getFirst().outcome().code());
    }

    @Test
    void acceptsQuoteOptionOverHttpAndRejectsAnotherUsersQuote() {
        var client = WebTestClient.bindToController(new PromptAnalysisController(preflight),
            new StreamingController(null, execution(false), null, planner)).build();
        String prompt = "안녕하세요! 회의 내용을 요약해줘.";
        var quote = client.post().uri("/v1/chat/analyze").header("X-User-Id", user.toString())
            .contentType(MediaType.APPLICATION_JSON).bodyValue(Map.of("model", SONNET, "prompt", prompt, "max_tokens", 800))
            .exchange().expectStatus().isOk().expectBody(PromptQuote.class).returnResult().getResponseBody();
        assertTrue(quote != null && quote.recommendedOptionId() == Id.OPT_1_MODEL_AND_PROMPT);

        var body = Map.of("model", SONNET, "messages", ChatInput.text(prompt).messages(), "max_tokens", 800,
            "stream", false, "cache", false, "quoteId", quote.quoteId(), "selectedOptionId", "OPT_1_MODEL_AND_PROMPT");
        client.post().uri("/v1/chat/completions").header("X-User-Id", UUID.randomUUID().toString())
            .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON)
            .bodyValue(body).exchange().expectStatus().isEqualTo(410);
        assertTrue(holds.isEmpty());
        var response = client.post().uri("/v1/chat/completions").header("X-User-Id", user.toString())
            .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON)
            .bodyValue(body).exchange().expectStatus().isOk()
            .expectBody(String.class).returnResult().getResponseBody();
        assertTrue(response != null && response.contains(HAIKU) && response.contains("hello"));
        assertEquals(HAIKU, settlements.getFirst().modelCharge().executedTariff().model());
    }

    private CompletionExecution execution(boolean pause) {
        var adapter = new LlmProviderAdapter() {
            @Override
            public LlmProvider provider() {
                return LlmProvider.ANTHROPIC;
            }

            @Override
            public Flux<StreamEvent> stream(Request request) {
                calls.add(request);
                var response = Flux.<StreamEvent>just(new StreamEvent.Text("hello"));
                return response.concatWith(pause ? Flux.never() : Flux.just(new StreamEvent.Usage(7, 2, 1)));
            }
        };
        var cache = new ResponseCache() {
            @Override
            public Mono<String> find(Key key) {
                return Mono.error(new AssertionError("Cache disabled in this scenario"));
            }

            @Override
            public Mono<Void> store(Key key, String response) {
                return Mono.error(new AssertionError("Cache disabled in this scenario"));
            }
        };
        var metered = new MeteredGateway(reservations, List.of(adapter), null, cache,
            Duration.ofSeconds(1), Duration.ofSeconds(1));
        return new CompletionExecution(null, metered, prices, planner, quotes, reservations);
    }

    private CompletionExecution.Command command(PromptQuote quote, Id id, Boolean accept) {
        return new CompletionExecution.Command(UUID.randomUUID(), user, "hash", SONNET, ChatInput.text(quote.originalPrompt()),
            quote.originalMaxTokens(), false, quote.quoteId(), id, accept);
    }
}
