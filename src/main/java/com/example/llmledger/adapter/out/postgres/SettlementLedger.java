package com.example.llmledger.adapter.out.postgres;

import com.example.llmledger.domain.settlement.Settlement;
import com.example.llmledger.domain.settlement.SettlementView;
import io.r2dbc.spi.Row;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

@Component
public final class SettlementLedger {
    private final DatabaseClient database;
    private final JsonMapper json = JsonMapper.builder().build();

    public SettlementLedger(DatabaseClient database) {
        this.database = database;
    }

    public Mono<Void> record(Settlement settlement) {
        return recordBatch(List.of(settlement));
    }

    public Mono<Void> recordBatch(List<Settlement> settlements) {
        if (settlements.isEmpty()) {
            return Mono.empty();
        }
        var rows = settlements.stream().map(LedgerRow::from).toList();
        // Only rows inserted by this statement contribute to the account debit.
        return database.sql("""
            WITH recorded AS (
                INSERT INTO settlement_ledger (
                    idempotency_key, user_id, request_hash, reserved_credits, charged_credits,
                    streamed_tokens, outcome, billing_source, pricing_policy_version, model_id,
                    optimization_status, original_estimated_tokens, saved_tokens,
                    provider, requested_model, executed_model, input_unit_price, output_unit_price,
                    cached_input_unit_price, saved_credits
                )
                SELECT "requestId", "userId", decode("requestHash", 'hex'), reserved, charged,
                       tokens, outcome, source, policy, model, optimization, "originalEstimate", "savedTokens",
                       provider, "requestedModel", "executedModel", "inputPrice", "outputPrice",
                       "cachedInputPrice", "savedCredits"
                FROM jsonb_to_recordset(CAST(:batch AS jsonb)) AS input(
                    "requestId" uuid, "userId" uuid, "requestHash" text, reserved bigint, charged bigint,
                    tokens bigint, outcome text, source text, policy text, model text,
                    optimization text, "originalEstimate" int, "savedTokens" int,
                    provider text, "requestedModel" text, "executedModel" text, "inputPrice" bigint,
                    "outputPrice" bigint, "cachedInputPrice" bigint, "savedCredits" bigint
                )
                ORDER BY "userId", "requestId"
                ON CONFLICT (idempotency_key) DO NOTHING
                RETURNING user_id, charged_credits
            ), totals AS MATERIALIZED (
                SELECT user_id, sum(charged_credits)::bigint AS charged
                FROM recorded GROUP BY user_id
            ), locked_accounts AS MATERIALIZED (
                SELECT account.user_id
                FROM user_credits AS account JOIN totals USING (user_id)
                ORDER BY account.user_id
                FOR NO KEY UPDATE OF account
            )
            UPDATE user_credits AS account
            SET balance_credits = account.balance_credits - totals.charged, updated_at = now()
            FROM totals JOIN locked_accounts USING (user_id)
            WHERE account.user_id = totals.user_id
            """).bind("batch", json.writeValueAsString(rows)).fetch().rowsUpdated().then();
    }

    private record LedgerRow(
            UUID requestId, UUID userId, String requestHash, long reserved, long charged,
            long tokens, String outcome, String source, String policy, String model, String optimization,
            int originalEstimate, int savedTokens, String provider, String requestedModel, String executedModel,
            Long inputPrice, Long outputPrice, Long cachedInputPrice, long savedCredits) {

        static LedgerRow from(Settlement settlement) {
            var hold = settlement.hold();
            var pricing = settlement.pricing();
            var optimization = hold.optimization();
            var charge = settlement.modelCharge();
            var tariff = charge == null ? null : charge.executedTariff();
            return new LedgerRow(hold.requestId(), hold.userId(), hold.requestHash(), hold.reservedCredits(),
                settlement.chargedCredits(), settlement.streamedTokens(), settlement.outcome().code(),
                pricing.source().name(), pricing.version(), pricing.model(), optimization.status(),
                optimization.originalEstimatedTokens(), optimization.savedTokens(),
                tariff == null ? null : tariff.provider().code(), charge == null ? null : charge.requestedModel(),
                tariff == null ? null : tariff.model(), tariff == null ? null : tariff.inputUnitPrice(),
                tariff == null ? null : tariff.outputUnitPrice(), tariff == null ? null : tariff.cachedInputUnitPrice(),
                charge == null ? 0L : charge.savedCredits());
        }
    }

    private static final String USER_SETTLEMENTS = """
        SELECT idempotency_key, settled_at, outcome, reserved_credits, charged_credits, released_credits,
               streamed_tokens, billing_source, pricing_policy_version, requested_model,
               COALESCE(executed_model, model_id) AS executed_model, provider, saved_credits
        FROM settlement_ledger
        WHERE user_id = :userId
        """;

    public Mono<SettlementView.Recorded> find(UUID userId, UUID requestId) {
        return database.sql(USER_SETTLEMENTS + "AND idempotency_key = :requestId")
            .bind("userId", userId).bind("requestId", requestId)
            .map((row, metadata) -> recorded(row)).one();
    }

    public Flux<Entry> history(UUID userId, Cursor cursor, int limit) {
        String boundary = cursor == null ? "" : "AND (settled_at, idempotency_key) < (:before, :beforeRequestId)\n";
        var query = database.sql(USER_SETTLEMENTS + boundary + """
            ORDER BY settled_at DESC, idempotency_key DESC
            LIMIT :limit
            """).bind("userId", userId).bind("limit", limit);
        if (cursor != null) {
            query = query.bind("before", cursor.settledAt()).bind("beforeRequestId", cursor.requestId());
        }
        return query.map((row, metadata) -> new Entry(row.get("idempotency_key", UUID.class),
            row.get("settled_at", OffsetDateTime.class), recorded(row))).all();
    }

    private static SettlementView.Recorded recorded(Row row) {
        return new SettlementView.Recorded(row.get("outcome", String.class),
            row.get("reserved_credits", Long.class), row.get("charged_credits", Long.class),
            row.get("released_credits", Long.class), row.get("streamed_tokens", Long.class),
            row.get("billing_source", String.class), row.get("pricing_policy_version", String.class),
            row.get("requested_model", String.class), row.get("executed_model", String.class),
            row.get("provider", String.class), row.get("saved_credits", Long.class));
    }

    public record Cursor(OffsetDateTime settledAt, UUID requestId) {}

    public record Entry(UUID requestId, OffsetDateTime settledAt, SettlementView.Recorded settlement) {}

    public Flux<Usage> usage(UUID userId, OffsetDateTime from, OffsetDateTime to) {
        return database.sql("""
            SELECT provider, COALESCE(executed_model, model_id) AS model, billing_source,
                   count(*) AS requests, sum(streamed_tokens) AS streamed_tokens,
                   sum(charged_credits) AS charged_credits, sum(released_credits) AS released_credits
            FROM settlement_ledger
            WHERE user_id = :userId AND settled_at >= :from AND settled_at < :to
            GROUP BY provider, COALESCE(executed_model, model_id), billing_source
            ORDER BY charged_credits DESC, provider, model, billing_source
            """)
            .bind("userId", userId).bind("from", from).bind("to", to)
            .map((row, metadata) -> new Usage(row.get("provider", String.class), row.get("model", String.class),
                row.get("billing_source", String.class), row.get("requests", Long.class),
                row.get("streamed_tokens", BigDecimal.class), row.get("charged_credits", BigDecimal.class),
                row.get("released_credits", BigDecimal.class))).all();
    }

    public record Usage(String provider, String executedModel, String billingSource, long requests,
                        BigDecimal streamedTokens, BigDecimal chargedCredits, BigDecimal releasedCredits) {}

    public Mono<Summary> summary(UUID userId) {
        return database.sql("""
            SELECT count(*) AS requests, coalesce(sum(charged_credits), 0)::bigint AS charged,
                   coalesce(sum(released_credits), 0)::bigint AS released
            FROM settlement_ledger WHERE user_id = :userId
            """).bind("userId", userId)
            .map((row, metadata) -> new Summary(row.get("requests", Long.class),
                row.get("charged", Long.class), row.get("released", Long.class)))
            .one();
    }

    public record Summary(long requests, long chargedCredits, long releasedCredits) {}
}
