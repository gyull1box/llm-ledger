package com.example.llmledger.application.gateway;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.llmledger.adapter.in.web.CreditController;
import com.example.llmledger.adapter.out.postgres.PgPromptHistory;
import com.example.llmledger.adapter.out.redis.BalanceReconciliation;
import com.example.llmledger.adapter.out.redis.RedisPromptQuotes;
import com.example.llmledger.application.port.ResponseCache;
import com.example.llmledger.domain.preflight.FeedbackType;
import com.example.llmledger.adapter.out.llm.LocalEmbeddings;
import com.example.llmledger.adapter.out.llm.SpringAiModels;
import com.example.llmledger.adapter.out.postgres.SemanticCache;
import com.example.llmledger.adapter.out.postgres.SettlementLedger;
import com.example.llmledger.adapter.out.postgres.SettlementLedgerService;
import com.example.llmledger.adapter.out.postgres.SettlementOutboxRelay;
import com.example.llmledger.adapter.out.redis.RedisCreditReservations;
import com.example.llmledger.adapter.out.redis.RedisDeliveryReceipts;
import com.example.llmledger.application.gateway.StreamingSettlement.Chunk;
import com.example.llmledger.application.port.CreditReservations.Decision;
import com.example.llmledger.domain.pricing.LlmProvider;
import com.example.llmledger.domain.pricing.ModelTariff;
import com.example.llmledger.domain.settlement.ModelCharge;
import com.example.llmledger.domain.settlement.OptimizationDecision;
import com.example.llmledger.domain.settlement.Settlement;
import com.example.llmledger.domain.settlement.SettlementView;
import com.example.llmledger.domain.settlement.Settlement.Hold;
import com.example.llmledger.domain.settlement.Settlement.Pricing;
import com.example.llmledger.adapter.out.postgres.SettlementRecoveryWorker;
import com.example.llmledger.adapter.out.redis.SettlementDeadLetters;
import org.springframework.data.domain.Range;
import com.example.llmledger.adapter.out.llm.provider.AnthropicProviderAdapter;
import com.example.llmledger.adapter.out.llm.provider.GeminiProviderAdapter;
import com.example.llmledger.adapter.out.llm.provider.OpenAiProviderAdapter;
import com.example.llmledger.adapter.out.llm.provider.ProviderSseClient;
import com.example.llmledger.application.port.LlmProviderAdapter;
import com.example.llmledger.domain.preflight.PromptQuote;
import com.example.llmledger.domain.preflight.RoutingOption.Id;
import com.example.llmledger.domain.preflight.TaskComplexity;
import io.r2dbc.spi.ConnectionFactories;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@Testcontainers(disabledWithoutDocker = true)
class GatewayContainersTest {
    private static final Duration LIMIT = Duration.ofSeconds(20);
    private static final String HASH = "0".repeat(64);

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
        DockerImageName.parse("pgvector/pgvector:0.8.1-pg16").asCompatibleSubstituteFor("postgres"))
        .withDatabaseName("gateway").withUsername("gateway").withPassword("gateway-local")
        .withCopyToContainer(MountableFile.forHostPath("infra/postgres/001-init.sql"),
            "/docker-entrypoint-initdb.d/001-init.sql");

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7.4-alpine").withExposedPorts(6379);

    @Container
    static final GenericContainer<?> WIREMOCK = new GenericContainer<>("wiremock/wiremock:3.13.1")
        .withExposedPorts(8080)
        .withCopyToContainer(MountableFile.forHostPath("infra/wiremock/mappings"), "/home/wiremock/mappings");

    private static LettuceConnectionFactory redisFactory;
    private static DatabaseClient sql;
    private static RedisCreditReservations reservations;
    private static SettlementOutboxRelay relay;
    private static WebClient wiremock;
    private static String wiremockUrl;

    @BeforeAll
    static void connect() {
        sql = DatabaseClient.create(ConnectionFactories.get("r2dbc:postgresql://gateway:gateway-local@"
            + POSTGRES.getHost() + ":" + POSTGRES.getMappedPort(5432) + "/gateway"));
        redisFactory = new LettuceConnectionFactory(new RedisStandaloneConfiguration(REDIS.getHost(), REDIS.getMappedPort(6379)));
        redisFactory.afterPropertiesSet();
        reservations = new RedisCreditReservations(new ReactiveStringRedisTemplate(redisFactory), sql);
        relay = new SettlementOutboxRelay(reservations, new SettlementLedgerService(new SettlementLedger(sql)));
        wiremockUrl = "http://" + WIREMOCK.getHost() + ":" + WIREMOCK.getMappedPort(8080);
        wiremock = WebClient.create(wiremockUrl);
    }

    @AfterAll
    static void disconnect() {
        if (redisFactory != null) {
            redisFactory.destroy();
        }
    }

    @Test
    void approvesOneOfTwentyConcurrentHolds() {
        UUID user = UUID.randomUUID();
        var exercise = seed(user, 1000)
            .thenMany(Flux.range(0, 20).flatMap(i -> reservations.reserve(new Hold(UUID.randomUUID(), user, HASH, 800))))
            .collectList().flatMap(decisions -> reservations.balance(user).doOnNext(balance -> {
                assertEquals(1, decisions.stream().filter(Decision.ACCEPTED::equals).count());
                assertEquals(19, decisions.stream().filter(Decision.INSUFFICIENT::equals).count());
                assertEquals(200, balance);
            }));
        StepVerifier.create(exercise).expectNext(200L).expectComplete().verify(LIMIT);
    }

    @Test
    void immediatelyReleasesUnusedPartWhenClientCancels() {
        UUID user = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        var billing = new StreamingSettlement(reservations);
        var pricing = new Pricing(Pricing.Source.PRIMARY, "test", "test", 1);

        StepVerifier.create(seed(user, 2000).thenMany(billing.stream(new Hold(id, user, HASH, 2000), pricing,
                () -> Flux.just(new Chunk("partial", 500)).concatWith(Flux.never()))))
            .expectNext("partial").thenCancel().verify(LIMIT);

        var refund = Flux.interval(Duration.ZERO, Duration.ofMillis(25))
            .concatMap(ignored -> reservations.balance(user)).filter(balance -> balance == 1500).next();
        StepVerifier.create(refund.then(relay.flush()).then(ledger(id)))
            .assertNext(entry -> {
                assertEquals("CANCELLED", entry.get("status"));
                assertEquals(500L, entry.get("charged_credits"));
                assertEquals(1500L, entry.get("released_credits"));
            }).expectComplete().verify(LIMIT);
    }

    @Test
    void recoversLatestStreamCheckpointOnceWhenHoldOutlivesGateway() {
        UUID user = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        var hold = new Hold(id, user, HASH, 2000);
        var redis = new ReactiveStringRedisTemplate(redisFactory);
        var pricing = new Pricing(Pricing.Source.FALLBACK, "test", "fallback", 2);
        var billing = new StreamingSettlement(reservations);
        String journal = "billing:request:" + id;

        // Leave the stream open while the relay handles an expired lease, before any termination hook.
        var recover = Flux.interval(Duration.ZERO, Duration.ofMillis(25)).onBackpressureDrop()
            .concatMap(ignored -> redis.<String, String>opsForHash().get(journal, "checkpoint"))
            .filter(snapshot -> snapshot.contains("\"500\"")).next()
            .then(redis.delete("hold:" + id))
            .then(redis.opsForZSet().add("billing:deadlines", id.toString(), 0))
            .then(relay.flush()).then(relay.flush()).thenReturn(true);

        var exercise = seed(user, 2000).thenMany(billing.stream(hold, pricing,
                () -> Flux.just(new Chunk("first", 100), new Chunk("second", 400)).concatWith(Flux.never()))
            .takeUntilOther(recover));

        StepVerifier.create(exercise)
            .expectNext("first", "second").expectComplete().verify(LIMIT);

        StepVerifier.create(ledger(id).zipWith(reservations.balance(user))).assertNext(result -> {
            var entry = result.getT1();
            assertEquals("FAILED", entry.get("status"));
            assertEquals("FALLBACK", entry.get("billing_source"));
            assertEquals(1000L, entry.get("charged_credits"));
            assertEquals(1000L, entry.get("released_credits"));
            assertEquals(1000L, result.getT2());
        }).expectComplete().verify(LIMIT);
    }
    @Test
    void auditsWithoutRepairAndDefersRepairDuringHoldAndOutbox() {
        UUID user = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        var redis = new ReactiveStringRedisTemplate(redisFactory);
        var hold = new Hold(id, user, HASH, 200);
        var audit = new BalanceReconciliation(redis, sql, false);
        var repair = new BalanceReconciliation(redis, sql, true);
        var pricing = new Pricing(Pricing.Source.PRIMARY, "test", "test", 1);

        var exercise = seed(user, 1000)
            .then(audit.reconcile(user)).doOnNext(result -> {
                assertEquals("OBSERVED", result.status());
                assertNull(result.observedCredits());
            })
            .then(reservations.reserve(hold))
            .then(repair.reconcile(user)).doOnNext(result -> {
                assertEquals("SKIPPED", result.status());
                assertEquals(800L, result.observedCredits());
            })
            .then(reservations.settle(new Settlement(hold, new Settlement.Outcome.Completed(), 100, 100, pricing)))
            .then(repair.reconcile(user)).doOnNext(result -> {
                assertEquals("SKIPPED", result.status());
                assertEquals(900L, result.observedCredits());
            })
            .then(relay.flush())
            .then(sql.sql("UPDATE user_credits SET balance_credits = 975 WHERE user_id = :id")
                .bind("id", user).fetch().rowsUpdated())
            .then(audit.reconcile(user));

        StepVerifier.create(exercise).assertNext(result -> {
            assertEquals("MATCHED", result.status());
            assertEquals(900L, result.expectedCredits());
        }).expectComplete().verify(LIMIT);
    }

    @Test
    void reclaimsAnExpiredHoldWithoutUsageOnlyOnce() {
        UUID user = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        var redis = new ReactiveStringRedisTemplate(redisFactory);
        var exercise = seed(user, 1000)
            .then(reservations.reserve(new Hold(id, user, HASH, 200)))
            .then(redis.delete("hold:" + id))
            .then(redis.opsForZSet().add("hold:expirations", id.toString(), 0))
            .then(relay.flush()).then(relay.flush())
            .then(ledger(id).zipWith(reservations.balance(user)));

        StepVerifier.create(exercise).assertNext(result -> {
            assertEquals("EXPIRED_RECLAIMED", result.getT1().get("status"));
            assertEquals(0L, result.getT1().get("charged_credits"));
            assertEquals(200L, result.getT1().get("released_credits"));
            assertEquals(1000L, result.getT2());
        }).expectComplete().verify(LIMIT);
    }

    @Test
    void validatesDeliveryReceiptsAndKeepsOnlyCumulativeConfirmedUsage() {
        UUID user = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        var hold = new Hold(id, user, HASH, 1000);
        var redis = new ReactiveStringRedisTemplate(redisFactory);
        var receipts = new RedisDeliveryReceipts(redis, Duration.ofSeconds(15));
        var pricing = new Pricing(Pricing.Source.PRIMARY, "test", "test", 1);
        var first = new Settlement(hold, new Settlement.Outcome.Failed(), 20, 20, pricing);
        var last = new Settlement(hold, new Settlement.Outcome.Completed(), 20, 30, pricing);

        var exercise = seed(user, 1000).then(reservations.reserve(hold))
            .then(receipts.issue(first, false)).cast(RedisDeliveryReceipts.Issue.Issued.class)
            .flatMap(initial -> receipts.issue(last, true).cast(RedisDeliveryReceipts.Issue.Issued.class)
                .flatMap(terminal -> {
                    var one = initial.receipt();
                    var two = terminal.receipt();
                    assertEquals(1, one.sequence());
                    assertEquals(2, two.sequence());
                    return receipts.acknowledge(id, UUID.randomUUID(), two.sequence(), two.receipt())
                        .doOnNext(result -> assertEquals(RedisDeliveryReceipts.Acknowledgement.INACTIVE, result))
                        .then(receipts.acknowledge(id, user, two.sequence(), one.receipt()))
                        .doOnNext(result -> assertEquals(RedisDeliveryReceipts.Acknowledgement.INVALID, result))
                        .then(receipts.acknowledge(id, user, two.sequence(), two.receipt()))
                        .doOnNext(result -> assertEquals(RedisDeliveryReceipts.Acknowledgement.FINAL, result))
                        .then(receipts.acknowledge(id, user, one.sequence(), one.receipt()))
                        .doOnNext(result -> assertEquals(RedisDeliveryReceipts.Acknowledgement.DUPLICATE, result))
                        .then(receipts.acknowledge(id, user, two.sequence(), two.receipt()))
                        .doOnNext(result -> assertEquals(RedisDeliveryReceipts.Acknowledgement.DUPLICATE, result));
                }))
            .then(redis.<String, String>opsForHash().get("billing:request:" + id, "ack_checkpoint"))
            .doOnNext(snapshot -> assertTrue(snapshot.contains("\"30\"")))
            .then(relay.flush())
            .then(redis.hasKey("billing:receipts:" + id))
            .doOnNext(exists -> assertEquals(false, exists))
            .then(ledger(id)).doOnNext(entry -> {
                assertEquals("SETTLED", entry.get("status"));
                assertEquals(30L, entry.get("charged_credits"));
            }).then();

        StepVerifier.create(exercise).expectComplete().verify(LIMIT);
    }

    @Test
    void recoversOnlyConfirmedOutputAfterAckStreamLosesItsLease() {
        UUID user = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        var hold = new Hold(id, user, HASH, 1000);
        var redis = new ReactiveStringRedisTemplate(redisFactory);
        var receipts = new RedisDeliveryReceipts(redis, Duration.ofSeconds(15));
        var pricing = new Pricing(Pricing.Source.PRIMARY, "test", "test", 1);
        var confirmed = new Settlement(hold, new Settlement.Outcome.Failed(), 20, 20, pricing);
        var unconfirmed = new Settlement(hold, new Settlement.Outcome.Failed(), 45, 45, pricing);

        var exercise = seed(user, 1000).then(reservations.reserve(hold))
            .then(receipts.issue(confirmed, false)).cast(RedisDeliveryReceipts.Issue.Issued.class)
            .flatMap(issued -> receipts.acknowledge(id, user, issued.receipt().sequence(), issued.receipt().receipt()))
            .doOnNext(result -> assertEquals(RedisDeliveryReceipts.Acknowledgement.ACCEPTED, result))
            .then(receipts.issue(unconfirmed, false))
            .then(redis.delete("hold:" + id))
            .then(redis.delete("billing:receipts:" + id))
            .then(redis.opsForZSet().add("hold:expirations", id.toString(), 0))
            .then(relay.flush()).then(relay.flush())
            .then(ledger(id).zipWith(reservations.balance(user)));

        StepVerifier.create(exercise).assertNext(result -> {
            assertEquals("FAILED", result.getT1().get("status"));
            assertEquals(20L, result.getT1().get("charged_credits"));
            assertEquals(980L, result.getT2());
        }).expectComplete().verify(LIMIT);
    }

    @Test
    void pausesReceiptIssuanceUntilAnAckFreesSpaceAndRejectsLateFinalAck() {
        UUID user = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        var hold = new Hold(id, user, HASH, 1000);
        var redis = new ReactiveStringRedisTemplate(redisFactory);
        var receipts = new RedisDeliveryReceipts(redis, Duration.ofSeconds(15));
        var pricing = new Pricing(Pricing.Source.PRIMARY, "test", "test", 1);
        var partial = new Settlement(hold, new Settlement.Outcome.Failed(), 20, 20, pricing);
        var completion = new Settlement(hold, new Settlement.Outcome.Completed(), 20, 30, pricing);

        var exercise = seed(user, 1000).then(reservations.reserve(hold))
            .thenMany(Flux.range(0, 32).concatMap(ignored -> receipts.issue(partial, false)))
            .cast(RedisDeliveryReceipts.Issue.Issued.class).last()
            .flatMap(last -> receipts.issue(completion, true).doOnNext(result ->
                    assertTrue(result instanceof RedisDeliveryReceipts.Issue.WindowFull))
                .then(receipts.acknowledge(id, user, last.receipt().sequence(), last.receipt().receipt()))
                .doOnNext(result -> assertEquals(RedisDeliveryReceipts.Acknowledgement.ACCEPTED, result)))
            .then(receipts.issue(completion, true)).cast(RedisDeliveryReceipts.Issue.Issued.class)
            .flatMap(finalIssue -> redis.<String, String>opsForHash().put("billing:request:" + id, "ack_until", "1")
                .then(redis.opsForZSet().add("hold:expirations", id.toString(), 0))
                .then(receipts.acknowledge(id, user, finalIssue.receipt().sequence(), finalIssue.receipt().receipt()))
                .doOnNext(result -> assertEquals(RedisDeliveryReceipts.Acknowledgement.INACTIVE, result)))
            .then(relay.flush()).then(ledger(id));

        StepVerifier.create(exercise).assertNext(result -> {
            assertEquals("FAILED", result.get("status"));
            assertEquals(20L, result.get("charged_credits"));
        }).expectComplete().verify(LIMIT);
    }

    @Test
    void findsOwnedSettlementAcrossHoldOutboxAndLedger() {
        UUID user = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        var controller = new CreditController(reservations, new SettlementLedger(sql));
        var hold = new Hold(id, user, HASH, 200);
        var pricing = new Pricing(Pricing.Source.PRIMARY, "test", "fixture", 1);
        var settlement = new Settlement(hold, new Settlement.Outcome.Completed(), 80, 100, pricing);

        StepVerifier.create(seed(user, 1000).then(seed(other, 1000)).then(reservations.reserve(hold))
                .then(controller.settlement(user, id)))
            .expectNext(new CreditController.RequestSettlement(id, new SettlementView.Held(200)))
            .expectComplete().verify(LIMIT);
        StepVerifier.create(controller.settlement(other, id))
            .expectErrorMatches(error -> error instanceof ResponseStatusException status
                && status.getStatusCode().value() == 404).verify(LIMIT);
        StepVerifier.create(reservations.settle(settlement).then(controller.settlement(user, id)))
            .expectNext(new CreditController.RequestSettlement(id, new SettlementView.PendingLedger(200)))
            .expectComplete().verify(LIMIT);
        StepVerifier.create(relay.flush().then(controller.settlement(user, id)))
            .expectNext(new CreditController.RequestSettlement(id, new SettlementView.Recorded(
                "COMPLETED", 200, 100, 100, 80, "PRIMARY", "test", null, "fixture", null, 0)))
            .expectComplete().verify(LIMIT);
        StepVerifier.create(controller.settlement(other, id))
            .expectErrorMatches(error -> error instanceof ResponseStatusException status
                && status.getStatusCode().value() == 404).verify(LIMIT);
    }

    @Test
    void pagesOnlyOwnedSettlementsAcrossEqualTimestamps() {
        UUID owner = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        var descending = Flux.just(first, second).sort((left, right) ->
            right.toString().compareTo(left.toString())).collectList();
        var ledger = new SettlementLedger(sql);
        var controller = new CreditController(reservations, ledger);
        var pricing = new Pricing(Pricing.Source.PRIMARY, "test", "fixture", 1);
        var rows = java.util.List.of(
            new Settlement(new Hold(first, owner, HASH, 100), new Settlement.Outcome.Completed(), 25, 25, pricing),
            new Settlement(new Hold(second, owner, HASH, 100), new Settlement.Outcome.Completed(), 30, 30, pricing),
            new Settlement(new Hold(UUID.randomUUID(), other, HASH, 100), new Settlement.Outcome.Completed(), 40, 40, pricing));

        var exercise = seed(owner, 1000).then(seed(other, 1000)).then(ledger.recordBatch(rows))
            .then(descending).flatMap(expected -> controller.history(owner, 1, null, null)
                .flatMap(page -> {
                    assertEquals(expected.getFirst(), page.entries().getFirst().requestId());
                    var cursor = page.nextCursor();
                    assertEquals(expected.getFirst(), cursor.requestId());
                    return controller.history(owner, 1, cursor.settledAt(), cursor.requestId())
                        .doOnNext(next -> {
                            assertEquals(expected.getLast(), next.entries().getFirst().requestId());
                            assertEquals(cursor.settledAt(), next.entries().getFirst().settledAt());
                            assertNull(next.nextCursor());
                        });
                }));
        StepVerifier.create(exercise).expectNextCount(1).expectComplete().verify(LIMIT);
    }

    @Test
    void aggregatesOwnedUsageByModelAndSourceWithinHalfOpenPeriod() {
        UUID user = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        UUID included = UUID.randomUUID();
        UUID cached = UUID.randomUUID();
        UUID excluded = UUID.randomUUID();
        var ledger = new SettlementLedger(sql);
        var controller = new CreditController(reservations, ledger);
        var from = OffsetDateTime.parse("2026-12-01T00:00:00Z");
        var to = from.plusDays(1);
        var primary = new Pricing(Pricing.Source.PRIMARY, "test", "fixture", 1);
        var cache = new Pricing(Pricing.Source.CACHE, "test", "fixture", 1);
        var rows = java.util.List.of(
            new Settlement(new Hold(included, user, HASH, 100), new Settlement.Outcome.Completed(), 25, 25, primary),
            new Settlement(new Hold(cached, user, HASH, 100), new Settlement.Outcome.Completed(), 10, 10, cache),
            new Settlement(new Hold(excluded, user, HASH, 100), new Settlement.Outcome.Completed(), 50, 50, primary),
            new Settlement(new Hold(UUID.randomUUID(), other, HASH, 100), new Settlement.Outcome.Completed(), 75, 75, primary));
        var exercise = seed(user, 1000).then(seed(other, 1000)).then(ledger.recordBatch(rows))
            .then(sql.sql("""
                UPDATE settlement_ledger SET settled_at = CASE WHEN idempotency_key = :excluded THEN :to ELSE :from END
                WHERE user_id IN (:user, :other)
                """).bind("excluded", excluded).bind("to", to).bind("from", from)
                .bind("user", user).bind("other", other).fetch().rowsUpdated())
            .then(controller.usage(user, from, to));

        StepVerifier.create(exercise).assertNext(summary -> {
            assertEquals(2, summary.groups().size());
            var direct = summary.groups().getFirst();
            assertEquals("fixture", direct.executedModel());
            assertEquals("PRIMARY", direct.billingSource());
            assertEquals(1, direct.requests());
            assertEquals(25L, direct.streamedTokens().longValueExact());
            assertEquals(25L, direct.chargedCredits().longValueExact());
            assertEquals(75L, direct.releasedCredits().longValueExact());
            assertEquals("CACHE", summary.groups().getLast().billingSource());
            assertEquals(10L, summary.groups().getLast().chargedCredits().longValueExact());
        }).expectComplete().verify(LIMIT);
    }

    @Test
    void usesFallbackForHalfOfRequestsAndRecordsItsRate() {
        UUID user = UUID.randomUUID();
        var models = springAiModels();
        var gateway = gateway(models);
        var prompts = new String[] {"hello", "phase3-rate-limit", "another normal request", "phase3-slow"};
        var exercise = seed(user, 2000)
            .then(models.primary(ChatInput.text("Warm local client"), 25).then())
            .thenMany(Flux.range(0, prompts.length).concatMap(index -> {
            UUID id = UUID.randomUUID();
            return gateway.stream(id, user, HASH, ChatInput.text(prompts[index]), 25, false)
                .collectList().doOnNext(text -> assertTrue(text.stream().anyMatch(part ->
                    part.contains(index % 2 == 0 ? "primary-mock" : "fallback-mock"))))
                .then(relay.flush()).then(ledger(id)).doOnNext(row -> {
                    assertEquals(index % 2 == 0 ? "PRIMARY" : "FALLBACK", row.get("billing_source"));
                    assertEquals("SETTLED", row.get("status"));
                    assertEquals(0L, (long) row.get("charged_credits") % (index % 2 == 0 ? 3 : 2));
                });
        }));
        StepVerifier.create(exercise).expectNextCount(4).expectComplete().verify(LIMIT);
    }

    @Test
    void similarPromptHitsPgvectorWithoutAnotherModelCall() {
        UUID user = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        var gateway = gateway();
        String words = "total ".repeat(12);
        var exercise = seed(user, 2000)
            .then(gateway.stream(UUID.randomUUID(), user, HASH, words + "today", 25).then())
            .then(requestCount())
            .flatMap(before -> gateway.stream(id, user, "1".repeat(64), words + "please", 25).then()
                .then(requestCount()).doOnNext(after -> assertEquals(before, after)))
            .then(relay.flush()).then(ledger(id));
        StepVerifier.create(exercise).assertNext(row -> {
            assertEquals("CACHE_HIT", row.get("status"));
            assertEquals("CACHE", row.get("billing_source"));
        }).expectComplete().verify(LIMIT);
    }

    @Test
    void preflightMatchesOnlyOwnersRecentCacheAndStoresQuoteWithExpiry() {
        UUID user = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        String prompt = "신규 정산 모듈 배포 전 점검";
        var redis = new ReactiveStringRedisTemplate(redisFactory);
        var cache = new SemanticCache(sql);
        var history = new PgPromptHistory(sql);
        var preflight = new PromptPreflight(history, new RedisPromptQuotes(redis), new ModelQuotePlanner(testPrices()));
        var key = new ResponseCache.Key(user, "chat-v1:32:primary-mock", LocalEmbeddings.HASH_MODEL,
            HASH, LocalEmbeddings.hashVector(prompt));

        var exercise = seed(user, 1000).then(seed(other, 1000))
            .then(cache.store(key, "cached"))
            .then(history.findSimilar(other, prompt).hasElement()).doOnNext(found -> assertTrue(!found))
            .then(preflight.analyze(user, prompt, 32))
            .flatMap(quote -> {
                var match = quote.feedback().stream()
                    .filter(feedback -> feedback.type() == FeedbackType.SIMILAR_HISTORY_WARNING)
                    .findFirst().orElseThrow();
                assertTrue(match.cacheId() > 0);
                assertTrue(match.similarity() >= 0.90);
                String redisKey = "quote:" + quote.quoteId();
                return redis.opsForValue().get(redisKey).zipWith(redis.getExpire(redisKey))
                    .doOnNext(entry -> {
                        assertTrue(entry.getT1().contains(user.toString()));
                        assertTrue(entry.getT2().compareTo(Duration.ofSeconds(290)) >= 0);
                        assertTrue(entry.getT2().compareTo(Duration.ofSeconds(300)) <= 0);
                    });
            });
        StepVerifier.create(exercise).expectNextCount(1).expectComplete().verify(LIMIT);
    }

    @Test
    void recordsExecutedProviderRatesAndDoesNotDebitDuplicateSettlement() {
        UUID user = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        var ledger = new SettlementLedger(sql);
        var tariff = new ModelTariff("claude-3-5-haiku", LlmProvider.ANTHROPIC, 2, 4, 1);
        var pricing = new Pricing(Pricing.Source.PRIMARY, "test", tariff.model(), 1);
        var settlement = new Settlement(new Hold(id, user, HASH, 200), new Settlement.Outcome.Completed(),
            10, tariff.cost(20, 10, 10), pricing, new ModelCharge("claude-3-7-sonnet", tariff, 140));
        var exercise = seed(user, 1000).then(ledger.record(settlement)).then(ledger.record(settlement))
            .then(sql.sql("""
                SELECT provider, requested_model, executed_model, input_unit_price, output_unit_price,
                       cached_input_unit_price, held_credits, settled_credits, saved_credits, balance_credits
                FROM settlement_ledger JOIN user_credits USING (user_id)
                WHERE idempotency_key = :id
                """).bind("id", id).fetch().one());

        StepVerifier.create(exercise).assertNext(row -> {
            assertEquals("anthropic", row.get("provider"));
            assertEquals("claude-3-7-sonnet", row.get("requested_model"));
            assertEquals("claude-3-5-haiku", row.get("executed_model"));
            assertEquals(2L, row.get("input_unit_price"));
            assertEquals(4L, row.get("output_unit_price"));
            assertEquals(1L, row.get("cached_input_unit_price"));
            assertEquals(200L, row.get("held_credits"));
            assertEquals(70L, row.get("settled_credits"));
            assertEquals(140L, row.get("saved_credits"));
            assertEquals(930L, row.get("balance_credits"));
        }).expectComplete().verify(LIMIT);
    }

    @Test
    void recoversASettlementFromRedisStreamAfterPostgresRetriesAreExhausted() {
        UUID user = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        var redis = new ReactiveStringRedisTemplate(redisFactory);
        var streams = redis.<String, String>opsForStream();
        var hold = new Hold(id, user, HASH, 200, new OptimizationDecision.Accepted(180, 30));
        var tariff = new ModelTariff("gpt-4o-mini", LlmProvider.OPENAI, 1, 1, 0);
        var pricing = new Pricing(Pricing.Source.PRIMARY, "test", tariff.model(), 1);
        var settlement = new Settlement(hold, new Settlement.Outcome.Completed(), 70, 70, pricing,
            new ModelCharge("gpt-4o", tariff, 45));
        var healthyHold = new Hold(UUID.randomUUID(), user, HASH, 60);
        var healthy = new Settlement(healthyHold, new Settlement.Outcome.Completed(), 40, 40, pricing);
        var worker = new SettlementRecoveryWorker(new SettlementDeadLetters(redis),
            new SettlementLedgerService(new SettlementLedger(sql)));

        var setupFailure = sql.sql("CREATE SEQUENCE dlq_insert_attempts").fetch().rowsUpdated()
            .then(sql.sql("""
                CREATE FUNCTION fail_dlq_insert() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    IF NEW.idempotency_key = TG_ARGV[0]::uuid THEN
                        PERFORM nextval('dlq_insert_attempts');
                        RAISE EXCEPTION 'forced ledger insert failure';
                    END IF;
                    RETURN NEW;
                END;
                $$
                """).fetch().rowsUpdated())
            .then(sql.sql("""
                CREATE TRIGGER fail_dlq_insert BEFORE INSERT ON settlement_ledger
                FOR EACH ROW EXECUTE FUNCTION fail_dlq_insert('%s')
                """.formatted(id)).fetch().rowsUpdated());
        var restore = sql.sql("DROP TRIGGER IF EXISTS fail_dlq_insert ON settlement_ledger").fetch().rowsUpdated();
        var exercise = seed(user, 1000)
            .then(reservations.reserve(hold)).doOnNext(decision -> assertEquals(Decision.ACCEPTED, decision))
            .then(reservations.settle(settlement))
            .then(reservations.reserve(healthyHold)).doOnNext(decision -> assertEquals(Decision.ACCEPTED, decision))
            .then(reservations.settle(healthy))
            .then(setupFailure)
            .then(relay.flush())
            .then(sql.sql("SELECT last_value FROM dlq_insert_attempts")
                .map((row, metadata) -> row.get("last_value", Long.class)).one())
            .doOnNext(attempts -> assertEquals(5L, attempts))
            .then(ledger(id).hasElement()).doOnNext(recorded -> assertEquals(false, recorded))
            .then(ledger(healthyHold.requestId()).hasElement()).doOnNext(recorded -> assertTrue(recorded))
            .then(streams.range("settlement:dlq", Range.unbounded()).single())
            .doOnNext(record -> {
                assertEquals(id.toString(), record.getValue().get("request_id"));
                assertEquals("70", record.getValue().get("charged"));
                assertEquals("200", record.getValue().get("reserved"));
                assertEquals("30", record.getValue().get("saved_tokens"));
                assertEquals("45", record.getValue().get("saved_credits"));
            })
            .then(reservations.pending().any(id::equals)).doOnNext(pending -> assertEquals(false, pending))
            .then(worker.recover())
            .then(streams.range("settlement:dlq", Range.unbounded()).single().flatMap(record ->
                redis.execute(RedisScript.of("""
                    redis.call('XCLAIM', KEYS[1], ARGV[1], 'stopped-worker', 0, ARGV[2], 'IDLE', 15000, 'JUSTID')
                    return 1
                    """, Long.class), java.util.List.of("settlement:dlq"),
                    java.util.List.of("settlement-recovery", record.getId().getValue())).single()))
            .then(restore)
            .then(new SettlementRecoveryWorker(new SettlementDeadLetters(redis),
                new SettlementLedgerService(new SettlementLedger(sql))).recover())
            .then(worker.recover())
            .then(streams.size("settlement:dlq")).doOnNext(size -> assertEquals(0L, size))
            .then(streams.pending("settlement:dlq", "settlement-recovery"))
            .doOnNext(summary -> assertEquals(0L, summary.getTotalPendingMessages()))
            .then(reservations.balance(user)).doOnNext(balance -> assertEquals(890L, balance))
            .then(sql.sql("""
                SELECT ledger.charged_credits, ledger.released_credits, account.balance_credits,
                       ledger.executed_model, ledger.saved_credits, ledger.optimization_status, ledger.saved_tokens
                FROM settlement_ledger ledger JOIN user_credits account USING (user_id)
                WHERE ledger.idempotency_key = :id
                """).bind("id", id).fetch().one());

        StepVerifier.create(exercise).assertNext(row -> {
            assertEquals(70L, row.get("charged_credits"));
            assertEquals(130L, row.get("released_credits"));
            assertEquals(890L, row.get("balance_credits"));
            assertEquals("gpt-4o-mini", row.get("executed_model"));
            assertEquals(45L, row.get("saved_credits"));
            assertEquals("ACCEPTED", row.get("optimization_status"));
            assertEquals(30, row.get("saved_tokens"));
        }).expectComplete().verify(LIMIT);
    }

    @Test
    void wiremockRoutesNativeProviderFixturesAndRateLimitResponses() {
        var transport = new ProviderSseClient();
        var endpoints = java.util.List.<LlmProviderAdapter>of(
            new OpenAiProviderAdapter(transport, wiremockUrl + "/openai", false, ""),
            new AnthropicProviderAdapter(transport, wiremockUrl + "/anthropic", false, ""),
            new GeminiProviderAdapter(transport, wiremockUrl + "/gemini", false, ""));
        var test = Flux.fromIterable(endpoints).concatMap(adapter -> {
            var model = switch (adapter.provider()) {
                case OPENAI -> "gpt-4o";
                case ANTHROPIC -> "claude-3-7-sonnet";
                case GEMINI -> "gemini-2.5-pro";
            };
            var normal = new LlmProviderAdapter.Request(model, ChatInput.text("local test"), 32);
            var rateLimited = new LlmProviderAdapter.Request(model, ChatInput.text("provider-429"), 32);
            return adapter.stream(normal).collectList().doOnNext(events -> {
                assertTrue(events.contains(new LlmProviderAdapter.StreamEvent.Text(adapter.provider().code())));
                assertTrue(events.stream().anyMatch(LlmProviderAdapter.StreamEvent.Usage.class::isInstance));
            }).then(adapter.stream(rateLimited).then(Mono.just(false))
                .onErrorReturn(ModelRouter.ModelUnavailable.class, true));
        });
        StepVerifier.create(test).expectNext(true, true, true).expectComplete().verify(LIMIT);
    }

    @Test
    void masksApprovedPromptAtWireMockAndRestoresSplitSsePlaceholders() {
        UUID user = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        String prompt = "pii-split-fixture 고객명: 예시인, 연락처 010-0000-0000 및 pii-test@example.com";
        var flow = meteredFlow();
        var exercise = seed(user, 1_000_000).then(flow.preflight().analyze(user, prompt, 100, "gpt-4o-mini"))
            .flatMap(quote -> {
                assertTrue(quote.feedback().stream().anyMatch(item -> item.type() == FeedbackType.PII_MASKED_WARNING));
                assertTrue(quote.maskedPromptPreview().contains("<PHONE_1> 및 <EMAIL_1>"));
                assertTrue(quote.maskedPromptPreview().contains("<NAME_1>"));
                return flow.quotes().find(user, quote.quoteId()).flatMap(stored -> {
                    assertTrue(!stored.originalPrompt().contains("010-0000-0000"));
                    assertTrue(!stored.structuredOptimizedPrompt().contains("pii-test@example.com"));
                    return flow.execution().resolve(new CompletionExecution.Command(id, user, HASH, quote.requestedModel(),
                        ChatInput.text(prompt), 100, true, quote.quoteId(), Id.OPT_2_PROMPT_ONLY, true));
                });
            })
            .flatMap(run -> run.output().collectList())
            .doOnNext(parts -> assertEquals("예시인의 연락처는 010-0000-0000 및 pii-test@example.com 입니다.", String.join("", parts)))
            .then(relay.flush()).then(meteredRow(id));
        StepVerifier.create(exercise).assertNext(row -> {
            assertEquals("SETTLED", row.get("status"));
            assertEquals(4_200L, row.get("settled_credits"));
        }).expectComplete().verify(LIMIT);
    }
    @Test
    void lowComplexityAnthropicQuoteRunsHaikuAndPersistsSavings() {
        UUID user = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        String prompt = "안녕하세요. 회의 자료를 요약해줘. " + "팀은 회의 자료를 모두 검토했습니다. ".repeat(5) + "감사합니다.";
        var flow = meteredFlow();
        var action = seed(user, 5_000_000).then(flow.preflight().analyze(user, prompt, 100, "claude-3-7-sonnet"))
            .flatMap(quote -> {
                assertEquals(TaskComplexity.LOW, quote.complexity());
                assertEquals(Id.OPT_1_MODEL_AND_PROMPT, quote.recommendedOptionId());
                var option = quote.recommendations().getFirst();
                assertEquals("claude-3-5-haiku", option.plan().targetModel());
                assertTrue(quote.estimate().savedInputTokens() > 0);
                return flow.execution().resolve(new CompletionExecution.Command(id, user, HASH, quote.requestedModel(),
                        ChatInput.text(prompt), 100, false, quote.quoteId(), Id.OPT_1_MODEL_AND_PROMPT, true))
                    .flatMap(run -> run.output().collectList())
                    .doOnNext(parts -> assertTrue(parts.contains("anthropic")))
                    .then(flow.quotes().find(user, quote.quoteId()).hasElement()).doOnNext(present -> assertTrue(!present))
                    .then(relay.flush()).then(meteredRow(id));
            });
        StepVerifier.create(action).assertNext(row -> {
            assertEquals("claude-3-7-sonnet", row.get("requested_model"));
            assertEquals("claude-3-5-haiku", row.get("executed_model"));
            assertEquals("ACCEPTED", row.get("optimization_status"));
            assertEquals(25_840L, row.get("settled_credits"));
            assertTrue((long) row.get("saved_credits") > 0);
        }).expectComplete().verify(LIMIT);
    }

    @Test
    void highComplexityRetainsFlagshipAndRefundsUnusedHoldOnCancel() {
        UUID user = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        String prompt = "아키텍처를 분석하고 코드 리뷰 결과를 정리해줘. 기존 정산 모듈의 데이터 정합성을 검증해줘.";
        var flow = meteredFlow();
        var quoteRef = new java.util.concurrent.atomic.AtomicReference<PromptQuote>();
        var stream = seed(user, 5_000_000).then(flow.preflight().analyze(user, prompt, 100, "claude-3-7-sonnet"))
            .flatMap(quote -> {
                quoteRef.set(quote);
                assertEquals(TaskComplexity.HIGH, quote.complexity());
                assertEquals(Id.OPT_2_PROMPT_ONLY, quote.recommendedOptionId());
                assertTrue(!quote.recommendations().getFirst().selectable());
                return flow.execution().resolve(new CompletionExecution.Command(id, user, HASH, quote.requestedModel(),
                    ChatInput.text(prompt), 100, false, quote.quoteId(), Id.OPT_2_PROMPT_ONLY, true));
            }).flatMapMany(CompletionExecution.Run::output);
        StepVerifier.create(stream).expectNext("anthropic").thenCancel().verify(LIMIT);
        long partial = new org.springframework.ai.tokenizer.JTokkitTokenCountEstimator().estimate("anthropic") * 15_000L;
        var balance = Flux.interval(Duration.ZERO, Duration.ofMillis(25))
            .concatMap(ignored -> reservations.balance(user)).filter(amount -> amount == 5_000_000 - partial).next();
        StepVerifier.create(balance.then(relay.flush()).then(meteredRow(id))).assertNext(row -> {
            assertEquals("CANCELLED", row.get("status"));
            assertEquals("claude-3-7-sonnet", row.get("executed_model"));
            assertEquals(partial, row.get("settled_credits"));
            long held = quoteRef.get().recommendations().get(1).plan().estimatedCredits();
            assertEquals(held - partial, row.get("released_credits"));
        }).expectComplete().verify(LIMIT);
    }

    @Test
    void threeProvidersDebitOneWalletUsingTheirOwnUsageAndPrices() {
        UUID user = UUID.randomUUID();
        var flow = meteredFlow();
        var models = java.util.List.of("gpt-4o-mini", "claude-3-5-haiku", "gemini-2.5-flash");
        var expected = java.util.List.of(4_050L, 25_840L, 16_880L);
        var actions = seed(user, 1_000_000).thenMany(Flux.range(0, 3).concatMap(index -> {
            UUID id = UUID.randomUUID();
            var request = new CompletionExecution.Command(id, user, HASH, models.get(index),
                ChatInput.text("local prompt"), 100, false, null, null, null);
            return flow.execution().resolve(request).flatMap(run -> run.output().then())
                .then(relay.flush()).then(meteredRow(id))
                .doOnNext(row -> assertEquals(expected.get(index), row.get("settled_credits")));
        })).then(reservations.balance(user));
        StepVerifier.create(actions).expectNext(953_230L).expectComplete().verify(LIMIT);
    }

    private static ModelPricingRegistry testPrices() {
        return new ModelPricingRegistry(new ModelPricingProperties("test-catalog", java.util.List.of(
            new ModelTariff("gpt-4o-mini", LlmProvider.OPENAI, 150, 600, 75),
            new ModelTariff("claude-3-7-sonnet", LlmProvider.ANTHROPIC, 3000, 15000, 300),
            new ModelTariff("claude-3-5-haiku", LlmProvider.ANTHROPIC, 800, 4000, 80),
            new ModelTariff("gemini-2.5-flash", LlmProvider.GEMINI, 300, 2500, 30))));
    }

    private static MeteredFlow meteredFlow() {
        var prices = testPrices();
        var planner = new ModelQuotePlanner(prices);
        var quotes = new RedisPromptQuotes(new ReactiveStringRedisTemplate(redisFactory));
        var transport = new ProviderSseClient();
        var metered = new MeteredGateway(reservations, java.util.List.of(
                new OpenAiProviderAdapter(transport, wiremockUrl + "/openai", false, ""),
                new AnthropicProviderAdapter(transport, wiremockUrl + "/anthropic", false, ""),
                new GeminiProviderAdapter(transport, wiremockUrl + "/gemini", false, "")),
            new LocalEmbeddings("hash", "unused", wiremockUrl), new SemanticCache(sql),
            Duration.ofSeconds(5), Duration.ofSeconds(5));
        return new MeteredFlow(new PromptPreflight(new PgPromptHistory(sql), quotes, planner),
            new CompletionExecution(gateway(), metered, prices, planner, quotes, reservations), quotes);
    }

    private static Mono<Map<String, Object>> meteredRow(UUID id) {
        return sql.sql("""
            SELECT requested_model, executed_model, optimization_status, status,
                   settled_credits, released_credits, saved_credits
            FROM settlement_ledger WHERE idempotency_key = :id
            """).bind("id", id).fetch().one();
    }

    private record MeteredFlow(PromptPreflight preflight, CompletionExecution execution, RedisPromptQuotes quotes) {}

    @Test
    void drainsTwoOutboxBatchesOverTheSharedRedisConnection() {
        UUID user = UUID.randomUUID();
        var pricing = new Pricing(Pricing.Source.PRIMARY, "test", "test", 1);
        var enqueue = Flux.range(0, 96).flatMap(index -> {
            var hold = new Hold(UUID.randomUUID(), user, HASH, 10);
            return reservations.reserve(hold)
                .doOnNext(decision -> assertEquals(Decision.ACCEPTED, decision))
                .then(reservations.settle(new Settlement(hold, new Settlement.Outcome.Completed(), 1, 1, pricing)));
        }, 16).then();
        var exercise = seed(user, 2000).then(enqueue)
            .then(relay.flush()).then(relay.flush())
            .then(new SettlementLedger(sql).summary(user))
            .flatMap(summary -> reservations.balance(user).map(credits -> reactor.util.function.Tuples.of(summary, credits)));

        StepVerifier.create(exercise).assertNext(result -> {
            assertEquals(96L, result.getT1().requests());
            assertEquals(96L, result.getT1().chargedCredits());
            assertEquals(1904L, result.getT2());
        }).expectComplete().verify(LIMIT);
    }

    @Test
    void batchDebitsOnlyNewRowsAcrossAccountsAndConcurrentRetries() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        var ledger = new SettlementLedger(sql);
        var pricing = new Pricing(Pricing.Source.PRIMARY, "test", "fixture", 1);
        var one = new Settlement(new Hold(UUID.randomUUID(), first, HASH, 100),
            new Settlement.Outcome.Completed(), 10, 10, pricing);
        var two = new Settlement(new Hold(UUID.randomUUID(), first, HASH, 100),
            new Settlement.Outcome.Completed(), 20, 20, pricing);
        var three = new Settlement(new Hold(UUID.randomUUID(), second, HASH, 100),
            new Settlement.Outcome.Completed(), 7, 7, pricing);
        var exercise = seed(first, 1000).then(seed(second, 1000)).then(ledger.record(one))
            .then(Mono.when(ledger.recordBatch(java.util.List.of(one, two, three)),
                ledger.recordBatch(java.util.List.of(three, two, one))))
            .then(ledger.summary(first).zipWith(ledger.summary(second)))
            .flatMap(summaries -> reservations.balance(first).zipWith(reservations.balance(second))
                .doOnNext(balances -> {
                    assertEquals(970L, balances.getT1());
                    assertEquals(993L, balances.getT2());
                }).thenReturn(summaries));
        StepVerifier.create(exercise).assertNext(summaries -> {
            assertEquals(2L, summaries.getT1().requests());
            assertEquals(30L, summaries.getT1().chargedCredits());
            assertEquals(1L, summaries.getT2().requests());
            assertEquals(7L, summaries.getT2().chargedCredits());
        }).expectComplete().verify(LIMIT);
    }

    @Test
    void unreadableJournalDoesNotBlockOtherEntriesInTheRedisSnapshot() {
        UUID user = UUID.randomUUID();
        var redis = new ReactiveStringRedisTemplate(redisFactory);
        var pricing = new Pricing(Pricing.Source.PRIMARY, "test", "fixture", 1);
        var first = new Hold(UUID.randomUUID(), user, HASH, 50);
        var second = new Hold(UUID.randomUUID(), user, HASH, 50);
        var completed = new Settlement.Outcome.Completed();
        var journal = "billing:request:" + first.requestId();
        var field = redis.<String, String>opsForHash();
        var exercise = seed(user, 500)
            .then(reservations.reserve(first)).then(reservations.settle(new Settlement(first, completed, 3, 3, pricing)))
            .then(reservations.reserve(second)).then(reservations.settle(new Settlement(second, completed, 7, 7, pricing)))
            .then(field.put(journal, "charged", "invalid"))
            .then(relay.flush())
            .then(ledger(first.requestId()).hasElement().zipWith(ledger(second.requestId()).hasElement()))
            .doOnNext(visibility -> {
                assertEquals(false, visibility.getT1());
                assertEquals(true, visibility.getT2());
            })
            .then(field.put(journal, "charged", "3"))
            .then(redis.opsForZSet().add("billing:outbox", first.requestId().toString(), 0))
            .then(relay.flush())
            .then(new SettlementLedger(sql).summary(user));
        StepVerifier.create(exercise).assertNext(summary -> {
            assertEquals(2L, summary.requests());
            assertEquals(10L, summary.chargedCredits());
        }).expectComplete().verify(LIMIT);
    }

    private static Gateway gateway() {
        return gateway(springAiModels());
    }

    private static SpringAiModels springAiModels() {
        String endpoint = wiremockUrl + "/v1";
        return new SpringAiModels(endpoint, "fixture-key", "primary-mock", "wiremock",
            endpoint, "fallback-mock", wiremockUrl, "unused");
    }

    private static Gateway gateway(SpringAiModels models) {
        return new Gateway(reservations, models, new LocalEmbeddings("hash", "unused", wiremockUrl),
            new SemanticCache(sql), Duration.ofMillis(1200), Duration.ofSeconds(5));
    }

    private static Mono<Void> seed(UUID user, long credits) {
        return sql.sql("INSERT INTO user_credits (user_id, balance_credits) VALUES (:user, :credits)")
            .bind("user", user).bind("credits", credits).fetch().rowsUpdated().then();
    }

    private static Mono<Map<String, Object>> ledger(UUID requestId) {
        return sql.sql("SELECT status, charged_credits, released_credits, billing_source FROM settlement_ledger WHERE idempotency_key = :id")
            .bind("id", requestId).fetch().one();
    }

    private static Mono<RequestCount> requestCount() {
        return wiremock.post().uri("/__admin/requests/count")
            .bodyValue(Map.of("method", "POST", "urlPath", "/v1/chat/completions"))
            .retrieve().bodyToMono(RequestCount.class);
    }

    private record RequestCount(int count) {}
}
