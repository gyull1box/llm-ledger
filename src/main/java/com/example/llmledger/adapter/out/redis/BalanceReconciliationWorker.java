package com.example.llmledger.adapter.out.redis;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@Component
@ConditionalOnProperty(prefix = "gateway.reconciliation", name = "worker-enabled", havingValue = "true")
final class BalanceReconciliationWorker {
    private static final int BATCH_SIZE = 64;
    private final DatabaseClient database;
    private final BalanceReconciliation reconciliation;
    private final AtomicReference<UUID> cursor = new AtomicReference<>();

    BalanceReconciliationWorker(DatabaseClient database, BalanceReconciliation reconciliation) {
        this.database = database;
        this.reconciliation = reconciliation;
    }

    @Scheduled(fixedDelayString = "${gateway.reconciliation.worker-delay:30s}")
    public Mono<Void> run() {
        return Mono.defer(() -> {
            var query = database.sql("""
                SELECT user_id FROM user_credits
                WHERE CAST(:cursor AS uuid) IS NULL OR user_id > :cursor
                ORDER BY user_id LIMIT :limit
                """).bind("limit", BATCH_SIZE);
            var position = cursor.get();
            return (position == null ? query.bindNull("cursor", UUID.class) : query.bind("cursor", position))
                .map((row, metadata) -> row.get("user_id", UUID.class)).all().collectList()
                .flatMap(users -> Flux.fromIterable(users)
                    .concatMap(user -> reconciliation.reconcile(user, true))
                    .then(Mono.fromRunnable(() -> cursor.set(users.size() == BATCH_SIZE ? users.getLast() : null))));
        });
    }
}