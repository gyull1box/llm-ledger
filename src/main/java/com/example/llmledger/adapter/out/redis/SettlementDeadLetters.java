package com.example.llmledger.adapter.out.redis;

import com.example.llmledger.domain.settlement.Settlement;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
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
import tools.jackson.databind.json.JsonMapper;

@Component
public final class SettlementDeadLetters {
    static final String STREAM = "settlement:dlq";
    private static final String GROUP = "settlement-recovery";
    private static final int BATCH_SIZE = 32;
    private static final Duration CLAIM_IDLE = Duration.ofSeconds(10);
    private static final RedisScript<Long> PREPARE =
        RedisScript.of(new ClassPathResource("scripts/prepare-settlement-recovery.lua"), Long.class);
    private static final RedisScript<String> CLAIM =
        RedisScript.of(new ClassPathResource("scripts/claim-settlement-recovery.lua"), String.class);
    private static final RedisScript<Long> ACKNOWLEDGE =
        RedisScript.of(new ClassPathResource("scripts/acknowledge-settlement-recovery.lua"), Long.class);

    private final ReactiveStringRedisTemplate redis;
    private final ReactiveStreamOperations<String, String, String> stream;
    private final Consumer consumer = Consumer.from(GROUP, UUID.randomUUID().toString());
    private final AtomicReference<String> pendingCursor = new AtomicReference<>("0-0");
    private final JsonMapper json = JsonMapper.builder().build();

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
        return redis.execute(CLAIM, List.of(STREAM), List.of(GROUP, consumer.getName(),
                Long.toString(CLAIM_IDLE.toMillis()), pendingCursor.get(), Integer.toString(BATCH_SIZE)))
            .single().flatMapMany(encoded -> {
                var reply = json.readTree(encoded);
                pendingCursor.set(reply.get(0).asString());
                return Flux.fromIterable(reply.get(1)).map(entry -> {
                    var values = new LinkedHashMap<String, String>();
                    var fields = entry.get(1);
                    for (int index = 0; index < fields.size(); index += 2) {
                        values.put(fields.get(index).asString(), fields.get(index + 1).asString());
                    }
                    return MapRecord.create(STREAM, values).withId(RecordId.of(entry.get(0).asString()));
                });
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
