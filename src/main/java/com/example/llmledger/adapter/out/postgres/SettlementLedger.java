package com.example.llmledger.adapter.out.postgres;

import com.example.llmledger.domain.settlement.Settlement;
import com.example.llmledger.domain.settlement.ModelCharge;
import java.util.HexFormat;
import java.util.UUID;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

@Component
public final class SettlementLedger {
    private final DatabaseClient database;

    public SettlementLedger(DatabaseClient database) {
        this.database = database;
    }

    public Mono<Void> record(Settlement settlement) {
        var hold = settlement.hold();
        var pricing = settlement.pricing();
        var optimization = hold.optimization();
        // A retry after a committed insert finds no new row to debit.
        var statement = database.sql("""
            WITH recorded AS (
                INSERT INTO settlement_ledger (
                    idempotency_key, user_id, request_hash, reserved_credits, charged_credits,
                    streamed_tokens, outcome, billing_source, pricing_policy_version, model_id,
                    optimization_status, original_estimated_tokens, saved_tokens,
                    provider, requested_model, executed_model, input_unit_price, output_unit_price,
                    cached_input_unit_price, saved_credits
                ) VALUES (
                    :requestId, :userId, :requestHash, :reserved, :charged,
                    :tokens, :outcome, :source, :policy, :model,
                    :optimizationStatus, :originalEstimate, :savedTokens,
                    :provider, :requestedModel, :executedModel, :inputUnitPrice, :outputUnitPrice,
                    :cachedInputUnitPrice, :savedCredits
                )
                ON CONFLICT (idempotency_key) DO NOTHING
                RETURNING user_id, charged_credits
            )
            UPDATE user_credits AS account
            SET balance_credits = account.balance_credits - recorded.charged_credits, updated_at = now()
            FROM recorded
            WHERE account.user_id = recorded.user_id
            """)
            .bind("requestId", hold.requestId())
            .bind("userId", hold.userId())
            .bind("requestHash", HexFormat.of().parseHex(hold.requestHash()))
            .bind("reserved", hold.reservedCredits())
            .bind("charged", settlement.chargedCredits())
            .bind("tokens", settlement.streamedTokens())
            .bind("outcome", settlement.outcome().code())
            .bind("source", pricing.source().name())
            .bind("policy", pricing.version())
            .bind("model", pricing.model())
            .bind("optimizationStatus", optimization.status())
            .bind("originalEstimate", optimization.originalEstimatedTokens())
            .bind("savedTokens", optimization.savedTokens());
        return bindModelCharge(statement, settlement.modelCharge()).fetch().rowsUpdated().then();
    }

    private static DatabaseClient.GenericExecuteSpec bindModelCharge(
            DatabaseClient.GenericExecuteSpec statement, ModelCharge charge) {
        if (charge == null) {
            return statement.bindNull("provider", String.class)
                .bindNull("requestedModel", String.class)
                .bindNull("executedModel", String.class)
                .bindNull("inputUnitPrice", Long.class)
                .bindNull("outputUnitPrice", Long.class)
                .bindNull("cachedInputUnitPrice", Long.class)
                .bind("savedCredits", 0L);
        }
        var tariff = charge.executedTariff();
        return statement.bind("provider", tariff.provider().code())
            .bind("requestedModel", charge.requestedModel())
            .bind("executedModel", tariff.model())
            .bind("inputUnitPrice", tariff.inputUnitPrice())
            .bind("outputUnitPrice", tariff.outputUnitPrice())
            .bind("cachedInputUnitPrice", tariff.cachedInputUnitPrice())
            .bind("savedCredits", charge.savedCredits());
    }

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
