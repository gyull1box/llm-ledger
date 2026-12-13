package com.example.llmledger.application.gateway;

import com.example.llmledger.application.gateway.StreamingSettlement.Chunk;
import com.example.llmledger.application.gateway.StreamingSettlement.PricedChunk;
import com.example.llmledger.application.port.CreditReservations;
import com.example.llmledger.application.port.ModelStreams;
import com.example.llmledger.application.port.PromptEmbeddings;
import com.example.llmledger.application.port.ResponseCache;
import com.example.llmledger.domain.settlement.Settlement.Hold;
import com.example.llmledger.domain.settlement.OptimizationDecision;
import com.example.llmledger.domain.settlement.Settlement.Pricing;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.timelimiter.TimeLimiter;
import java.time.Duration;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@Service
public final class Gateway {
    private static final Logger LOG = LoggerFactory.getLogger(Gateway.class);
    private static final Pricing CACHE_PRICING = new Pricing(Pricing.Source.CACHE, "phase3-v1", "semantic-cache", 1);
    private final StreamingSettlement settlement;
    private final ModelRouter router;
    private final ModelStreams models;
    private final PromptEmbeddings embeddings;
    private final ResponseCache cache;

    public Gateway(CreditReservations reservations, ModelStreams models, PromptEmbeddings embeddings,
                   ResponseCache cache, @Value("${gateway.primary-timeout}") Duration primaryTimeout,
                   @Value("${gateway.fallback.timeout}") Duration fallbackTimeout) {
        this.settlement = new StreamingSettlement(reservations);
        this.models = models;
        this.embeddings = embeddings;
        this.cache = cache;
        var breaker = CircuitBreaker.of("primary", CircuitBreakerConfig.custom()
            .slidingWindowSize(10)
            .minimumNumberOfCalls(4)
            .failureRateThreshold(50)
            .waitDurationInOpenState(Duration.ofSeconds(15))
            .ignoreException(error -> !ModelRouter.isAvailabilityFailure(error))
            .build());
        this.router = new ModelRouter(breaker, TimeLimiter.of(primaryTimeout), TimeLimiter.of(fallbackTimeout));
    }

    public Flux<String> stream(UUID requestId, UUID userId, String hash, String prompt, int maxTokens) {
        return stream(requestId, userId, hash, ChatInput.text(prompt), maxTokens, true);
    }

    public Flux<String> stream(UUID requestId, UUID userId, String hash, ChatInput prompt,
                               int maxTokens, boolean cacheAllowed) {
        return stream(requestId, userId, hash, prompt, maxTokens, cacheAllowed, new OptimizationDecision.Skipped(), null);
    }

    public Flux<String> stream(UUID requestId, UUID userId, String hash, ChatInput prompt,
                               int maxTokens, boolean cacheAllowed, OptimizationDecision optimization, UUID quoteId) {
        return PiiGuardService.protect(prompt, cacheAllowed, (masked, allowCache) ->
            streamMasked(requestId, userId, hash, masked, maxTokens, allowCache, optimization, quoteId));
    }

    private Flux<String> streamMasked(UUID requestId, UUID userId, String hash, ChatInput prompt,
                                       int maxTokens, boolean cacheAllowed, OptimizationDecision optimization, UUID quoteId) {
        int promptTokens = countInput(prompt);
        var hold = new Hold(requestId, userId, hash, reservedCredits(promptTokens, maxTokens), optimization, quoteId);
        return settlement.streamPriced(hold, models.primaryPricing(), promptTokens,
            () -> route(hold, prompt, maxTokens, cacheAllowed)
                .takeUntilOther(Mono.delay(Duration.ofSeconds(570))
                    .then(Mono.error(new ModelRouter.ModelUnavailable("Request exceeded holding window", null)))));
    }

    public long estimateHold(ChatInput masked, int maxTokens) {
        return reservedCredits(countInput(masked), maxTokens);
    }

    private int countInput(ChatInput input) {
        return input.messages().stream().mapToInt(turn -> models.count(turn.content())).sum();
    }

    private long reservedCredits(int promptTokens, int maxTokens) {
        long rate = Math.max(CACHE_PRICING.creditsPerToken(),
            Math.max(models.primaryPricing().creditsPerToken(), models.fallbackPricing().creditsPerToken()));
        return (maxTokens + (long) promptTokens) * rate;
    }

    private Flux<PricedChunk> route(Hold hold, ChatInput prompt, int maxTokens, boolean cacheAllowed) {
        if (!cacheAllowed || prompt.messages().size() != 1 || !prompt.messages().getFirst().role().equals("user")) {
            return generate(prompt, maxTokens);
        }
        String namespace = "chat-v1:" + maxTokens + ":" + models.primaryPricing().model();
        return embeddings.vector(prompt.messages().getFirst().content())
            .map(vector -> new ResponseCache.Key(hold.userId(), namespace, embeddings.modelId(), hold.requestHash(), vector))
            .onErrorResume(error -> cacheMiss("embedding", error))
            .flatMapMany(key -> cache.find(key)
                .timeout(Duration.ofSeconds(1))
                .onErrorResume(error -> cacheMiss("lookup", error))
                .map(text -> new Chunk(text, models.count(text)))
                .filter(chunk -> chunk.tokens() > 0 && chunk.tokens() <= maxTokens)
                .map(chunk -> new PricedChunk(chunk, CACHE_PRICING))
                .flux()
                .switchIfEmpty(Flux.defer(() -> generateAndCache(key, prompt, maxTokens))))
            .switchIfEmpty(Flux.defer(() -> generate(prompt, maxTokens)));
    }

    private Flux<PricedChunk> generateAndCache(ResponseCache.Key key, ChatInput prompt, int maxTokens) {
        var content = new StringBuilder();
        return generate(prompt, maxTokens)
            .doOnNext(chunk -> content.append(chunk.chunk().text()))
            .concatWith(Mono.defer(() -> cache.store(key, content.toString())
                .timeout(Duration.ofSeconds(1))
                .onErrorResume(error -> cacheMiss("write", error))
                .then(Mono.<PricedChunk>empty())));
    }

    private Flux<PricedChunk> generate(ChatInput prompt, int maxTokens) {
        return router.route(() -> models.primary(prompt, maxTokens), models.primaryPricing(),
            () -> models.fallback(prompt, maxTokens), models.fallbackPricing());
    }

    private static <T> Mono<T> cacheMiss(String operation, Throwable error) {
        LOG.warn("Semantic cache {} unavailable: {}", operation, error.getClass().getSimpleName());
        return Mono.empty();
    }
}
