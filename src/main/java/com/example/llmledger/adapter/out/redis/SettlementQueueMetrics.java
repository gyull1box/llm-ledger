package com.example.llmledger.adapter.out.redis;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.ToDoubleFunction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

@Component
public final class SettlementQueueMetrics {
    private static final Logger LOG = LoggerFactory.getLogger(SettlementQueueMetrics.class);
    private static final RedisScript<String> LOAD =
        RedisScript.of(new ClassPathResource("scripts/read-settlement-metrics.lua"), String.class);

    private final ReactiveStringRedisTemplate redis;
    private final JsonMapper json = JsonMapper.builder().build();
    private final AtomicReference<Sample> latest = new AtomicReference<>();

    public SettlementQueueMetrics(ReactiveStringRedisTemplate redis, MeterRegistry registry) {
        this.redis = redis;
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

    @Scheduled(fixedDelayString = "${gateway.settlement.metrics-delay:PT5S}")
    public Mono<Void> refresh() {
        return Mono.defer(() -> redis.execute(LOAD,
                List.of(RedisCreditReservations.OUTBOX, SettlementDeadLetters.STREAM), List.of()).single())
            .timeout(Duration.ofSeconds(2))
            .doOnNext(payload -> {
                var data = json.readTree(payload);
                latest.set(new Sample(data.get("outbox").asLong(), data.get("deadLetters").asLong(),
                    data.get("readyDelayMillis").asLong(), data.get("deadLetterAgeMillis").asLong(),
                    System.nanoTime()));
            })
            .onErrorResume(error -> {
                LOG.debug("Could not sample settlement queues", error);
                return Mono.empty();
            })
            .then();
    }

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
