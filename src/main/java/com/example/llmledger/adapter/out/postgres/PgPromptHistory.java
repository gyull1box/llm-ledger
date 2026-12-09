package com.example.llmledger.adapter.out.postgres;

import com.example.llmledger.adapter.out.llm.LocalEmbeddings;
import com.example.llmledger.application.port.PromptHistory;
import java.time.Duration;
import java.util.UUID;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

@Component
public final class PgPromptHistory implements PromptHistory {
    private final DatabaseClient database;

    public PgPromptHistory(DatabaseClient database) {
        this.database = database;
    }

    @Override
    public Mono<Match> findSimilar(UUID userId, String prompt) {
        return Mono.defer(() -> database.sql("""
            WITH recent AS MATERIALIZED (
                SELECT cache_id, embedding
                FROM semantic_cache
                WHERE user_id = :user AND embedding_model = :model AND expires_at > now()
                    AND created_at >= now() - INTERVAL '1 day'
            )
            SELECT cache_id, 1.0 - (embedding <=> CAST(:embedding AS vector)) AS similarity
            FROM recent
            WHERE (embedding <=> CAST(:embedding AS vector)) <= 0.10
            ORDER BY embedding <=> CAST(:embedding AS vector), cache_id
            LIMIT 1
            """).bind("user", userId)
            .bind("model", LocalEmbeddings.HASH_MODEL)
            .bind("embedding", LocalEmbeddings.hashVector(prompt))
            .map((row, metadata) -> new Match(row.get("cache_id", Long.class),
                row.get("similarity", Double.class))).one())
            .timeout(Duration.ofSeconds(1));
    }
}

