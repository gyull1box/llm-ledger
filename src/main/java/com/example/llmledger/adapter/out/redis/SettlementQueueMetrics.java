package com.example.llmledger.adapter.out.redis;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.ToDoubleFunction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

@Component
public final class SettlementQueueMetrics {
    private static final Logger LOG = LoggerFactory.getLogger(SettlementQueueMetrics.class);
    private static final RedisScript<String> LOAD =
        RedisScript.of(new ClassPathResource("scripts/read-settlement-metrics.lua"), String.class);

    private final ReactiveStringRedisTemplate redis;
    private final SettlementQueueAlerts alerts;
    private final Map<SettlementQueueAlerts.Condition, TransitionCounters> transitionCounters =
        new EnumMap<>(SettlementQueueAlerts.Condition.class);
    private final long startedAt = System.nanoTime();
    private final AtomicReference<Set<SettlementQueueAlerts.Condition>> activeAlerts =
        new AtomicReference<>(Set.of());
    private final JsonMapper json = JsonMapper.builder().build();
    private final AtomicReference<Sample> latest = new AtomicReference<>();

    public SettlementQueueMetrics(ReactiveStringRedisTemplate redis, MeterRegistry registry,
            @Value("${gateway.settlement.alert.outbox-delay:PT30S}") Duration outboxDelay,
            @Value("${gateway.settlement.alert.dlq-count:1}") long deadLetterCount,
            @Value("${gateway.settlement.alert.stale-after:PT15S}") Duration staleAfter) {
        this.redis = redis;
        this.alerts = new SettlementQueueAlerts(outboxDelay, deadLetterCount, staleAfter);
        for (var condition : SettlementQueueAlerts.Condition.values()) {
            Gauge.builder("settlement.alert.active", activeAlerts,
                    state -> state.get().contains(condition) ? 1 : 0)
                .tag("condition", condition.name())
                .description("Whether a settlement alert condition is active").register(registry);
            transitionCounters.put(condition, new TransitionCounters(
                transitionCounter(registry, condition, "opened"), transitionCounter(registry, condition, "resolved")));
        }
        gauge(registry, "settlement.outbox.pending", "events", "Entries in the settlement outbox",
            sample -> sample.outbox());
        gauge(registry, "settlement.outbox.ready.delay", "seconds", "Time since the first outbox entry became eligible",
            sample -> sample.readyDelayMillis() / 1000.0);
        gauge(registry, "settlement.dlq.pending", "events", "Entries in the settlement dead-letter stream",
            sample -> sample.deadLetters());
        gauge(registry, "settlement.dlq.oldest.age", "seconds", "Age of the oldest settlement dead letter",
            sample -> sample.deadLetterAgeMillis() / 1000.0);
        gauge(registry, "settlement.metrics.sample.age", "seconds", "Time since the last successful Redis sample",
            sample -> (System.nanoTime() - sample.observedAt()) / 1_000_000_000.0);
    }

    @Bean(defaultCandidate = false)
    static ThreadPoolTaskScheduler settlementMetricsScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setThreadNamePrefix("settlement-metrics-");
        return scheduler;
    }

    @Scheduled(fixedDelayString = "${gateway.settlement.metrics-delay:PT5S}",
        scheduler = "settlementMetricsScheduler")
    public Mono<Void> refresh() {
        return Mono.defer(() -> redis.execute(LOAD,
                List.of(RedisCreditReservations.OUTBOX, SettlementDeadLetters.STREAM), List.of()).single())
            .timeout(Duration.ofSeconds(2))
            .doOnNext(payload -> {
                var data = json.readTree(payload);
                var sample = new Sample(data.get("outbox").asLong(), data.get("deadLetters").asLong(),
                    data.get("readyDelayMillis").asLong(), data.get("deadLetterAgeMillis").asLong(),
                    System.nanoTime());
                latest.set(sample);
                updateAlerts(true, sample);
            })
            .onErrorResume(error -> {
                LOG.debug("Could not sample settlement queues", error);
                updateAlerts(false, latest.get());
                return Mono.empty();
            })
            .then();
    }

    private void updateAlerts(boolean sampled, Sample sample) {
        long lastObservation = sample == null ? startedAt : sample.observedAt();
        long elapsed = System.nanoTime() - lastObservation;
        long delay = sample == null ? 0 : sample.readyDelayMillis();
        long deadLetters = sample == null ? 0 : sample.deadLetters();
        var previous = activeAlerts.get();
        var current = alerts.evaluate(previous, sampled, delay, deadLetters, elapsed);
        activeAlerts.set(current);
        for (var condition : SettlementQueueAlerts.Condition.values()) {
            if (current.contains(condition) && !previous.contains(condition)) {
                transitionCounters.get(condition).opened().increment();
                LOG.warn("Settlement alert opened: condition={}", condition);
            } else if (previous.contains(condition) && !current.contains(condition)) {
                transitionCounters.get(condition).resolved().increment();
                LOG.info("Settlement alert resolved: condition={}", condition);
            }
        }
    }

    private static Counter transitionCounter(MeterRegistry registry, SettlementQueueAlerts.Condition condition,
                                             String transition) {
        return Counter.builder("settlement.alert.transitions")
            .description("Settlement alert state transitions since process start")
            .tag("condition", condition.name())
            .tag("transition", transition)
            .register(registry);
    }

    private record TransitionCounters(Counter opened, Counter resolved) {}

    private void gauge(MeterRegistry registry, String name, String unit, String description,
                       ToDoubleFunction<Sample> value) {
        Gauge.builder(name, latest, source -> {
            var sample = source.get();
            return sample == null ? -1 : value.applyAsDouble(sample);
        }).description(description).baseUnit(unit).register(registry);
    }

    private record Sample(long outbox, long deadLetters, long readyDelayMillis,
                          long deadLetterAgeMillis, long observedAt) {}
}
