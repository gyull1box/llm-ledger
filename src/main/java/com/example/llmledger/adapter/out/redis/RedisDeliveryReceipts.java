package com.example.llmledger.adapter.out.redis;

import com.example.llmledger.domain.settlement.Settlement;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

@Component
public final class RedisDeliveryReceipts {
    private static final int MAX_UNCONFIRMED = 32;
    private static final RedisScript<Long> RECEIPTS =
        RedisScript.of(new ClassPathResource("scripts/delivery-receipts.lua"), Long.class);

    private final ReactiveStringRedisTemplate redis;
    private final SecureRandom random = new SecureRandom();
    private final JsonMapper json = JsonMapper.builder().build();

    private final long waitMillis;

    public RedisDeliveryReceipts(ReactiveStringRedisTemplate redis,
                                 @Value("${gateway.settlement.ack-wait:PT15S}") Duration wait) {
        if (wait.toMillis() < 1 || wait.compareTo(Duration.ofMinutes(10)) > 0) {
            throw new IllegalArgumentException("ACK wait must be between 1ms and 10 minutes");
        }
        this.waitMillis = wait.toMillis();
        this.redis = redis;
    }

    public Mono<Issue> issue(Settlement snapshot, boolean terminal) {
        return Mono.defer(() -> {
            byte[] secret = new byte[32];
            random.nextBytes(secret);
            var hold = snapshot.hold();
            return execute(hold.requestId(), hold.userId(), "issue", digest(secret),
                    Integer.toString(MAX_UNCONFIRMED), Boolean.toString(terminal),
                    json.writeValueAsString(RedisCreditReservations.arguments(snapshot, false)), Long.toString(waitMillis))
                .map(result -> switch (result.intValue()) {
                    case -1 -> new Issue.Inactive();
                    case 0 -> new Issue.WindowFull();
                    default -> new Issue.Issued(new Receipt(result,
                        Base64.getUrlEncoder().withoutPadding().encodeToString(secret)));
                });
        });
    }

    public Mono<Acknowledgement> acknowledge(UUID requestId, UUID owner, long sequence, String receipt) {
        if (sequence < 1 || receipt == null || !receipt.matches("[A-Za-z0-9_-]{43}")) {
            return Mono.just(Acknowledgement.INVALID);
        }
        byte[] secret = Base64.getUrlDecoder().decode(receipt);
        if (!Base64.getUrlEncoder().withoutPadding().encodeToString(secret).equals(receipt)) {
            return Mono.just(Acknowledgement.INVALID);
        }
        return execute(requestId, owner, "ack", Long.toString(sequence), digest(secret))
            .map(result -> switch (result.intValue()) {
                case -2 -> Acknowledgement.INVALID;
                case -1 -> Acknowledgement.INACTIVE;
                case 0 -> Acknowledgement.DUPLICATE;
                case 1 -> Acknowledgement.ACCEPTED;
                case 2 -> Acknowledgement.FINAL;
                default -> throw new IllegalStateException("Unexpected receipt result " + result);
            });
    }

    public Mono<Void> close(UUID requestId, UUID owner) {
        return execute(requestId, owner, "close", Long.toString(waitMillis)).then();
    }

    private Mono<Long> execute(UUID id, UUID owner, String operation, String... details) {
        var arguments = new ArrayList<>(List.of(operation, owner.toString(), id.toString()));
        arguments.addAll(List.of(details));
        return redis.execute(RECEIPTS, List.of(RedisCreditReservations.requestKey(id),
            "hold:" + id, "billing:receipts:" + id, RedisCreditReservations.DEADLINES), arguments).single();
    }

    private static String digest(byte[] secret) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(secret));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 unavailable", error);
        }
    }

    public record Receipt(long sequence, String receipt) {}

    public sealed interface Issue {
        record Issued(Receipt receipt) implements Issue {}
        record WindowFull() implements Issue {}
        record Inactive() implements Issue {}
    }

    public enum Acknowledgement {
        ACCEPTED, FINAL, DUPLICATE, INVALID, INACTIVE
    }
}
