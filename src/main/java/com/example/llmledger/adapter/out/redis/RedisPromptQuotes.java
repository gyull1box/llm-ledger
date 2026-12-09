package com.example.llmledger.adapter.out.redis;

import com.example.llmledger.application.port.PromptQuotes;
import com.example.llmledger.domain.preflight.PromptQuote;
import java.time.Duration;
import java.util.UUID;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

@Component
public final class RedisPromptQuotes implements PromptQuotes {
    private static final Duration TTL = Duration.ofSeconds(300);
    private final ReactiveStringRedisTemplate redis;
    private final JsonMapper json = JsonMapper.builder().build();

    public RedisPromptQuotes(ReactiveStringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    public Mono<Void> save(UUID userId, PromptQuote quote) {
        return Mono.defer(() -> redis.opsForValue().set("quote:" + quote.quoteId(),
            json.writeValueAsString(new OwnedQuote(userId, quote)), TTL))
            .filter(Boolean.TRUE::equals)
            .switchIfEmpty(Mono.error(new IllegalStateException("Quote was not stored")))
            .then();
    }

    @Override
    public Mono<PromptQuote> find(UUID userId, UUID quoteId) {
        return redis.opsForValue().get("quote:" + quoteId)
            .map(value -> json.readValue(value, OwnedQuote.class))
            .filter(stored -> stored.userId().equals(userId))
            .map(OwnedQuote::quote);
    }

    public record OwnedQuote(UUID userId, PromptQuote quote) {}
}

