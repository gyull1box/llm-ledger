package com.example.llmledger.adapter.out.redis;

import com.example.llmledger.application.port.CreditReservations;
import com.example.llmledger.domain.pricing.LlmProvider;
import com.example.llmledger.domain.pricing.ModelTariff;
import com.example.llmledger.domain.settlement.ModelCharge;
import com.example.llmledger.domain.settlement.OptimizationDecision;
import com.example.llmledger.domain.settlement.Settlement;
import com.example.llmledger.domain.settlement.SettlementView;
import com.example.llmledger.domain.settlement.Settlement.Hold;
import com.example.llmledger.domain.settlement.Settlement.Outcome;
import com.example.llmledger.domain.settlement.Settlement.Pricing;
import com.example.llmledger.domain.settlement.CreditAmount;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.connection.Limit;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.util.retry.Retry;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
public final class RedisCreditReservations implements CreditReservations {
    private static final Logger LOG = LoggerFactory.getLogger(RedisCreditReservations.class);
    private static final int BATCH_SIZE = 64;
    private static final String PREFIX = "billing:";
    static final String OUTBOX = PREFIX + "outbox";
    static final String DEADLINES = "hold:expirations";
    static final String LEGACY_DEADLINES = PREFIX + "deadlines";
    static final String REVISION = PREFIX + "balance-revision";
    private static final RedisScript<Long> RESERVE =
        RedisScript.of(new ClassPathResource("scripts/reserve.lua"), Long.class);
    private static final RedisScript<Long> SETTLE =
        RedisScript.of(new ClassPathResource("scripts/settle.lua"), Long.class);
    private static final RedisScript<Long> CHECKPOINT =
        RedisScript.of(new ClassPathResource("scripts/checkpoint-settlement.lua"), Long.class);
    private static final RedisScript<String> LOAD_PENDING =
        RedisScript.of(new ClassPathResource("scripts/load-settlement-outbox.lua"), String.class);
    private static final RedisScript<Long> ACKNOWLEDGE =
        RedisScript.of(new ClassPathResource("scripts/acknowledge.lua"), Long.class);
    private static final RedisScript<Long> QUARANTINE =
        RedisScript.of(new ClassPathResource("scripts/quarantine-settlement.lua"), Long.class);
    private static final RedisScript<Long> DEFER =
        RedisScript.of("return redis.call('ZADD', KEYS[1], 'XX', ARGV[1], ARGV[2])", Long.class);

    private final ReactiveStringRedisTemplate redis;
    private final DatabaseClient database;
    private final JsonMapper json = JsonMapper.builder().build();

    public RedisCreditReservations(ReactiveStringRedisTemplate redis, DatabaseClient database) {
        this.redis = redis;
        this.database = database;
    }

    @Override
    public Mono<Decision> reserve(Hold hold) {
        return database.sql("""
            SELECT account.balance_credits, ledger.user_id AS request_owner, encode(ledger.request_hash, 'hex') AS hash
            FROM user_credits account
            LEFT JOIN settlement_ledger ledger ON ledger.idempotency_key = :requestId
            WHERE account.user_id = :userId
            """)
            .bind("userId", hold.userId())
            .bind("requestId", hold.requestId())
            .map((row, metadata) -> new Account(row.get("balance_credits", Long.class),
                row.get("request_owner", UUID.class), row.get("hash", String.class)))
            .one()
            .flatMap(account -> {
                if (account.requestOwner() != null) {
                    return Mono.just(account.requestOwner().equals(hold.userId()) && account.hash().equals(hold.requestHash())
                        ? Decision.DUPLICATE : Decision.CONFLICT);
                }
                long balance = account.balance();
                if (balance > CreditAmount.MAX || hold.reservedCredits() <= 0
                        || hold.reservedCredits() > CreditAmount.MAX) {
                    return Mono.error(new IllegalArgumentException("Credit amount outside supported range"));
                }
                var optimization = hold.optimization();
                var arguments = new ArrayList<>(List.of(hold.userId().toString(), hold.requestHash(),
                    Long.toString(hold.reservedCredits()), Long.toString(balance), UUID.randomUUID().toString(),
                    hold.requestId().toString(), optimization.status(),
                    Integer.toString(optimization.originalEstimatedTokens()), Integer.toString(optimization.savedTokens())));
                var keys = new ArrayList<>(List.of(balanceKey(hold.userId()), requestKey(hold.requestId()),
                    leaseKey(hold.requestId()), DEADLINES, REVISION));
                if (hold.quoteId() != null) {
                    arguments.add(hold.quoteId().toString());
                    keys.add("quote:" + hold.quoteId());
                    keys.add("quote:claim:" + hold.quoteId());
                }
                return execute(RESERVE, keys, arguments)
                    .map(result -> switch (result.intValue()) {
                        case 1 -> Decision.ACCEPTED;
                        case 0 -> Decision.DUPLICATE;
                        case -1 -> Decision.INSUFFICIENT;
                        case -2 -> Decision.CONFLICT;
                        case -3 -> Decision.QUOTE_EXPIRED;
                        case -4 -> Decision.QUOTE_IN_USE;
                        default -> throw new IllegalStateException("Unexpected reserve result: " + result);
                    });
            })
            .defaultIfEmpty(Decision.UNKNOWN_ACCOUNT);
    }

    @Override
    public Mono<Boolean> recordedOrHeld(UUID requestId) {
        return redis.hasKey(requestKey(requestId)).flatMap(found -> found ? Mono.just(true) :
            database.sql("SELECT 1 FROM settlement_ledger WHERE idempotency_key = :id")
                .bind("id", requestId).fetch().one().hasElement());
    }

    @Override
    public Mono<Void> settle(Settlement settlement) {
        return settle(settlement, false);
    }

    @Override
    public Mono<Void> checkpoint(Settlement partial) {
        UUID id = partial.hold().requestId();
        return execute(CHECKPOINT, List.of(requestKey(id), leaseKey(id)), arguments(partial, false))
            .flatMap(result -> result == 1 ? Mono.empty() :
                Mono.error(new IllegalStateException("Settlement checkpoint rejected: hold is inactive")));
    }

    private Mono<Void> settle(Settlement settlement, boolean expired) {
        var hold = settlement.hold();
        return execute(SETTLE, List.of(balanceKey(hold.userId()), requestKey(hold.requestId()),
                OUTBOX, leaseKey(hold.requestId()), DEADLINES, LEGACY_DEADLINES, REVISION), arguments(settlement, expired))
            .<Void>handle((result, sink) -> {
                if (result < 0) {
                    sink.error(new IllegalStateException("Redis settlement rejected: " + result));
                }
            })
            .then();
    }

    static List<String> arguments(Settlement settlement, boolean expired) {
        var pricing = settlement.pricing();
        var arguments = new ArrayList<>(List.of(settlement.hold().requestId().toString(),
            Long.toString(settlement.chargedCredits()), Long.toString(settlement.streamedTokens()),
            settlement.outcome().code(), pricing.source().name(), pricing.version(), pricing.model(),
            Long.toString(pricing.creditsPerToken()), Boolean.toString(expired)));
        var charge = settlement.modelCharge();
        if (charge != null) {
            var tariff = charge.executedTariff();
            arguments.addAll(List.of(charge.requestedModel(), tariff.model(), tariff.provider().name(),
                Long.toString(tariff.inputUnitPrice()), Long.toString(tariff.outputUnitPrice()),
                Long.toString(tariff.cachedInputUnitPrice()), Long.toString(charge.savedCredits())));
        }
        return arguments;
    }

    public Flux<UUID> pending() {
        return due(OUTBOX);
    }

    public Mono<Void> recoverExpired() {
        return recoverExpired(LEGACY_DEADLINES).then(recoverExpired(DEADLINES));
    }

    private Mono<Void> recoverExpired(String index) {
        return due(index).concatMap(id -> fields(id).flatMap(fields -> {
            if (!"HELD".equals(fields.get("state"))) {
                return redis.opsForZSet().remove(index, id.toString()).then();
            }
            var pricing = new Pricing(Pricing.Source.PRIMARY, "phase3-v1", "expired-hold", 1);
            return settle(new Settlement(hold(id, fields), new Outcome.ExpiredReclaimed(), 0, 0, pricing), true);
        })).then();
    }

    public Mono<SettlementView> findInFlight(UUID userId, UUID requestId) {
        return redis.<String, String>opsForHash()
            .multiGet(requestKey(requestId), List.of("user", "state", "reserved"))
            .handle((values, response) -> {
                if (!userId.toString().equals(values.get(0))) {
                    return;
                }
                long held = Long.parseLong(values.get(2));
                switch (values.get(1)) {
                    case "HELD" -> response.next(new SettlementView.Held(held));
                    case "SETTLED" -> response.next(new SettlementView.PendingLedger(held));
                    default -> response.error(new IllegalStateException("Unknown settlement journal state"));
                }
            });
    }

    public Mono<Long> balance(UUID userId) {
        return redis.opsForValue().get(balanceKey(userId)).map(Long::parseLong)
            .switchIfEmpty(Mono.defer(() -> database.sql("SELECT balance_credits FROM user_credits WHERE user_id = :userId")
                .bind("userId", userId)
                .map((row, metadata) -> row.get("balance_credits", Long.class)).one()));
    }

    private Flux<UUID> due(String key) {
        return redis.opsForZSet()
            .rangeByScore(key, Range.closed(0d, (double) Instant.now().toEpochMilli()), Limit.limit().count(BATCH_SIZE))
            .map(UUID::fromString)
            // Drain the bounded Redis reply before downstream handlers issue dependent commands.
            .collectList().flatMapMany(Flux::fromIterable);
    }

    public Flux<Settlement> loadPending() {
        return execute(LOAD_PENDING, List.of(OUTBOX),
                List.of(PREFIX + "request:", Integer.toString(BATCH_SIZE)))
            .flatMapMany(payload -> Flux.fromIterable(json.readTree(payload)))
            .concatMap(this::decodePending);
    }

    private Mono<Settlement> decodePending(JsonNode entry) {
        UUID id = UUID.fromString(entry.get(0).asString());
        try {
            var fields = new HashMap<String, String>();
            var pairs = entry.get(1);
            for (int index = 0; index < pairs.size(); index += 2) {
                fields.put(pairs.get(index).asString(), pairs.get(index + 1).asString());
            }
            return Mono.just(decode(id, fields));
        } catch (RuntimeException error) {
            LOG.warn("Deferring unreadable settlement journal {}", id, error);
            return defer(id).then(Mono.empty());
        }
    }

    static Settlement decode(UUID id, Map<String, String> fields) {
        var pricing = new Pricing(Pricing.Source.valueOf(fields.get("source")), fields.get("policy"),
            fields.get("model"), Long.parseLong(fields.get("rate")));
        ModelCharge charge = null;
        if (fields.containsKey("provider")) {
            var tariff = new ModelTariff(fields.get("executed_model"), LlmProvider.valueOf(fields.get("provider")),
                Long.parseLong(fields.get("input_unit_price")), Long.parseLong(fields.get("output_unit_price")),
                Long.parseLong(fields.get("cached_input_unit_price")));
            charge = new ModelCharge(fields.get("requested_model"), tariff, Long.parseLong(fields.get("saved_credits")));
        }
        return new Settlement(hold(id, fields), Outcome.fromCode(fields.get("outcome")),
            Long.parseLong(fields.get("tokens")), Long.parseLong(fields.get("charged")), pricing, charge);
    }

    public Mono<Void> quarantine(UUID id) {
        return execute(QUARANTINE, List.of(OUTBOX, requestKey(id), SettlementDeadLetters.STREAM),
            List.of(id.toString())).then();
    }

    public Mono<Void> acknowledge(UUID id) {
        return acknowledge(List.of(id));
    }

    public Mono<Void> acknowledge(List<UUID> ids) {
        if (ids.isEmpty()) {
            return Mono.empty();
        }
        var keys = new ArrayList<String>(ids.size() + 1);
        keys.add(OUTBOX);
        ids.stream().map(RedisCreditReservations::requestKey).forEach(keys::add);
        return execute(ACKNOWLEDGE, keys, ids.stream().map(UUID::toString).toList()).then();
    }

    public Mono<Void> defer(UUID id) {
        return execute(DEFER, List.of(OUTBOX),
            List.of(Long.toString(Instant.now().plusSeconds(5).toEpochMilli()), id.toString())).then();
    }

    private <T> Mono<T> execute(RedisScript<T> script, List<String> keys, List<String> arguments) {
        return redis.execute(script, keys, arguments).single()
            .retryWhen(Retry.backoff(3, Duration.ofMillis(100))
                .filter(error -> error instanceof RedisConnectionFailureException
                    || error instanceof TransientDataAccessException));
    }

    private Mono<Map<String, String>> fields(UUID id) {
        return redis.<String, String>opsForHash().entries(requestKey(id))
            .collectMap(Map.Entry::getKey, Map.Entry::getValue);
    }

    private static Hold hold(UUID id, Map<String, String> fields) {
        int original = Integer.parseInt(fields.getOrDefault("original_estimated_tokens", "0"));
        var optimization = switch (fields.getOrDefault("optimization", "SKIPPED")) {
            case "ACCEPTED" -> new OptimizationDecision.Accepted(original, Integer.parseInt(fields.get("saved_tokens")));
            case "REJECTED" -> new OptimizationDecision.Rejected(original);
            case "SKIPPED" -> new OptimizationDecision.Skipped();
            default -> throw new IllegalStateException("Unknown settlement optimization status");
        };
        return new Hold(id, UUID.fromString(fields.get("user")), fields.get("hash"),
            Long.parseLong(fields.get("reserved")), optimization,
            fields.containsKey("quote_id") ? UUID.fromString(fields.get("quote_id")) : null);
    }

    static String balanceKey(UUID userId) {
        return "user:credit:" + userId;
    }

    private static String leaseKey(UUID id) {
        return "hold:" + id;
    }

    static String requestKey(UUID id) {
        return PREFIX + "request:" + id;
    }

    private record Account(long balance, UUID requestOwner, String hash) {}
}
