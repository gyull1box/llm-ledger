package com.example.llmledger.adapter.out.redis;

import com.example.llmledger.domain.settlement.CreditAmount;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

@Service
public final class BalanceReconciliation {
    private static final RedisScript<String> RECONCILE =
        RedisScript.of(new ClassPathResource("scripts/reconcile-balance.lua"), String.class);

    private final ReactiveStringRedisTemplate redis;
    private final DatabaseClient database;
    private final boolean repairEnabled;
    private final JsonMapper json = JsonMapper.builder().build();

    public BalanceReconciliation(ReactiveStringRedisTemplate redis, DatabaseClient database,
                                 @Value("${gateway.reconciliation.repair-enabled:false}") boolean repairEnabled) {
        this.redis = redis;
        this.database = database;
        this.repairEnabled = repairEnabled;
    }

    public Mono<Result> reconcile(UUID userId) {
        return reconcile(userId, false);
    }

    Mono<Result> reconcile(UUID userId, boolean scheduled) {
        var keys = List.of(RedisCreditReservations.balanceKey(userId), RedisCreditReservations.REVISION,
            RedisCreditReservations.DEADLINES, RedisCreditReservations.LEGACY_DEADLINES,
            RedisCreditReservations.OUTBOX, SettlementDeadLetters.STREAM);
        return redis.execute(RECONCILE, keys, List.of()).single().flatMap(payload -> {
            var values = json.readTree(payload);
            var snapshot = new Snapshot(values.get(0).isNull() ? null : Long.valueOf(values.get(0).asString()),
                values.get(1).asString(), values.get(2).asBoolean());
            if (scheduled && (!snapshot.idle() || snapshot.balance() == null)) {
                return Mono.empty();
            }
            return database.sql("""
                SELECT (account.initial_credits - COALESCE((
                    SELECT sum(charged_credits) FROM settlement_ledger WHERE user_id = account.user_id
                ), 0))::bigint AS balance_credits
                FROM user_credits AS account WHERE account.user_id = :user
                """)
                .bind("user", userId)
                .map((row, metadata) -> row.get("balance_credits", Long.class)).one()
                .flatMap(expected -> compare(userId, keys, snapshot, expected));
        });
    }

    private Mono<Result> compare(UUID userId, List<String> keys, Snapshot snapshot, long expected) {
        if (expected < 0) {
            return Mono.error(new IllegalStateException("Ledger charges exceed the initial credits"));
        }
        if (Objects.equals(snapshot.balance(), expected)) {
            return Mono.just(new Result(null, expected, snapshot.balance(), "MATCHED"));
        }
        UUID auditId = UUID.randomUUID();
        boolean eligible = repairEnabled && snapshot.idle() && expected <= CreditAmount.MAX;
        String status = eligible ? "PENDING" : repairEnabled ? "SKIPPED" : "OBSERVED";
        var insert = database.sql("""
            INSERT INTO reconciliation_audit_log
                (reconciliation_id, user_id, expected_credits, observed_credits, repair_requested, repair_status)
            VALUES (:id, :user, :expected, :observed, :requested, :status)
            """).bind("id", auditId).bind("user", userId).bind("expected", expected)
            .bind("requested", repairEnabled).bind("status", status);
        insert = snapshot.balance() == null ? insert.bindNull("observed", Long.class)
            : insert.bind("observed", snapshot.balance());
        Mono<String> outcome = insert.fetch().rowsUpdated().thenReturn(status);
        if (eligible) {
            outcome = outcome.thenMany(redis.execute(RECONCILE, keys, List.of(snapshot.revision(),
                    Objects.toString(snapshot.balance(), ""), Long.toString(expected))))
                .single().flatMap(finalStatus -> database.sql("""
                    UPDATE reconciliation_audit_log
                    SET repair_status = :status, repaired_at = CASE WHEN :status = 'APPLIED' THEN now() END
                    WHERE reconciliation_id = :id
                    """).bind("status", finalStatus).bind("id", auditId).fetch().rowsUpdated().thenReturn(finalStatus));
        }
        return outcome.map(finalStatus -> new Result(auditId, expected, snapshot.balance(), finalStatus));
    }

    private record Snapshot(Long balance, String revision, boolean idle) {}

    public record Result(UUID reconciliationId, long expectedCredits, Long observedCredits, String status) {}
}
