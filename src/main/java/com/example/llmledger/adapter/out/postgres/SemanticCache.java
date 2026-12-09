package com.example.llmledger.adapter.out.postgres;

import com.example.llmledger.application.port.ResponseCache;
import java.util.HexFormat;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

@Component
public final class SemanticCache implements ResponseCache {
    private final DatabaseClient database;

    public SemanticCache(DatabaseClient database) {
        this.database = database;
    }

    @Override
    public Mono<String> find(Key key) {
        // Materialization keeps this lookup exact within the live, user-scoped rows.
        return bindScope(database.sql("""
            WITH scoped AS MATERIALIZED (
                SELECT cache_id, response_text, embedding
                FROM semantic_cache
                WHERE user_id = :userId AND cache_namespace = :namespace
                    AND embedding_model = :model AND expires_at > now()
            )
            SELECT response_text
            FROM scoped
            WHERE (embedding <=> CAST(:embedding AS vector)) <= 1.0 - 0.92
            ORDER BY embedding <=> CAST(:embedding AS vector), cache_id
            LIMIT 1
            """), key)
            .map((row, metadata) -> row.get("response_text", String.class))
            .one();
    }

    @Override
    public Mono<Void> store(Key key, String response) {
        return bindScope(database.sql("""
            INSERT INTO semantic_cache (
                user_id, cache_namespace, embedding_model, prompt_hash, embedding, response_text, expires_at
            ) VALUES (
                :userId, :namespace, :model, :hash, CAST(:embedding AS vector), :response, now() + interval '1 day'
            )
            ON CONFLICT (user_id, cache_namespace, embedding_model, prompt_hash)
            DO UPDATE SET embedding = EXCLUDED.embedding, response_text = EXCLUDED.response_text,
                created_at = now(), expires_at = EXCLUDED.expires_at
            WHERE semantic_cache.expires_at <= now()
            """), key)
            .bind("hash", HexFormat.of().parseHex(key.promptHash()))
            .bind("response", response)
            .fetch().rowsUpdated().then();
    }

    private static DatabaseClient.GenericExecuteSpec bindScope(DatabaseClient.GenericExecuteSpec query, Key key) {
        return query.bind("userId", key.userId()).bind("namespace", key.namespace())
            .bind("model", key.model()).bind("embedding", key.vector());
    }

}
