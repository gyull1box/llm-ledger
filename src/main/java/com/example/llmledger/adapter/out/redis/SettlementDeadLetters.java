package com.example.llmledger.adapter.out.redis;

import com.example.llmledger.domain.settlement.Settlement;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.PendingMessage;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.core.ReactiveStreamOperations;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@Component
public final class SettlementDeadLetters {
    static final String STREAM = "settlement:dlq";
    private static final String GROUP = "settlement-recovery";
    private static final int BATCH_SIZE = 32;
    private static final Duration CLAIM_IDLE = Duration.ofSeconds(10);
    private static final RedisScript<Long> PREPARE =
        RedisScript.of(new ClassPathResource("scripts/prepare-settlement-recovery.lua"), Long.class);
    private static final RedisScript<Long> ACKNOWLEDGE =
        RedisScript.of(new ClassPathResource("scripts/acknowledge-settlement-recovery.lua"), Long.class);

    private final ReactiveStringRedisTemplate redis;
    private final ReactiveStreamOperations<String, String, String> stream;
    private final Consumer consumer = Consumer.from(GROUP, UUID.randomUUID().toString());
    private final AtomicReference<String> pendingCursor = new AtomicReference<>("0-0");

    public SettlementDeadLetters(ReactiveStringRedisTemplate redis) {
        this.redis = redis;
        this.stream = redis.opsForStream();
    }

    @SuppressWarnings("unchecked") // Spring Data Redis uses generic stream offsets as varargs.
    public Flux<MapRecord<String, String, String>> readBatch() {
        return Flux.defer(() -> redis.execute(PREPARE, List.of(STREAM), List.of(GROUP)).single()
            .thenMany(claimPending().concatWith(Flux.defer(() -> stream.read(consumer,
                StreamReadOptions.empty().count(BATCH_SIZE), StreamOffset.create(STREAM, ReadOffset.lastConsumed()))))));
    }

    private Flux<MapRecord<String, String, String>> claimPending() {
        return stream.pending(STREAM, GROUP, Range.rightUnbounded(Range.Bound.exclusive(pendingCursor.get())), BATCH_SIZE)
            .flatMapMany(page -> {
                pendingCursor.set(page.size() == BATCH_SIZE ? page.get(page.size() - 1).getIdAsString() : "0-0");
                var ids = page.stream()
                    .filter(message -> message.getElapsedTimeSinceLastDelivery().compareTo(CLAIM_IDLE) >= 0)
                    .map(PendingMessage::getId)
                    .toArray(RecordId[]::new);
                return ids.length == 0 ? Flux.empty() : stream.claim(STREAM, GROUP, consumer.getName(), CLAIM_IDLE, ids);
            });
    }

    public Settlement decode(MapRecord<String, String, String> record) {
        return RedisCreditReservations.decode(UUID.fromString(record.getValue().get("request_id")), record.getValue());
    }

    public Mono<Void> acknowledge(MapRecord<String, String, String> record, UUID requestId) {
        return redis.execute(ACKNOWLEDGE, List.of(STREAM, RedisCreditReservations.requestKey(requestId)),
            List.of(GROUP, record.getId().getValue())).single().then();
    }
}

