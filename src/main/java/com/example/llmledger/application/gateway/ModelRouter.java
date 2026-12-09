package com.example.llmledger.application.gateway;

import com.example.llmledger.application.gateway.StreamingSettlement.Chunk;
import com.example.llmledger.application.gateway.StreamingSettlement.PricedChunk;
import com.example.llmledger.domain.settlement.Settlement.Pricing;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.reactor.circuitbreaker.operator.CircuitBreakerOperator;
import io.github.resilience4j.reactor.timelimiter.TimeLimiterOperator;
import io.github.resilience4j.timelimiter.TimeLimiter;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import reactor.core.publisher.Flux;

public final class ModelRouter {
    private final CircuitBreaker breaker;
    private final TimeLimiter primaryTimeout;
    private final TimeLimiter fallbackTimeout;

    public ModelRouter(CircuitBreaker breaker, TimeLimiter primaryTimeout, TimeLimiter fallbackTimeout) {
        this.breaker = breaker;
        this.primaryTimeout = primaryTimeout;
        this.fallbackTimeout = fallbackTimeout;
    }

    public Flux<PricedChunk> route(Supplier<Flux<Chunk>> primary, Pricing primaryPricing,
                                   Supplier<Flux<Chunk>> fallback, Pricing fallbackPricing) {
        return routeEvents(() -> Flux.defer(primary).map(chunk -> new PricedChunk(chunk, primaryPricing)),
            ignored -> true, ignored -> Flux.defer(fallback).map(chunk -> new PricedChunk(chunk, fallbackPricing)));
    }

    public <T> Flux<T> routeEvents(Supplier<Flux<T>> primary, java.util.function.Predicate<T> isVisible,
                                  java.util.function.Function<Throwable, Flux<T>> fallback) {
        return Flux.defer(() -> {
            var started = new AtomicBoolean();
            return Flux.defer(primary)
                .transformDeferred(TimeLimiterOperator.of(primaryTimeout))
                .transformDeferred(CircuitBreakerOperator.of(breaker))
                .doOnNext(event -> {
                    if (isVisible.test(event)) {
                        started.set(true);
                    }
                })
                .onErrorResume(error -> !started.get() && isAvailabilityFailure(error),
                    error -> Flux.defer(() -> fallback.apply(error))
                        .transformDeferred(TimeLimiterOperator.of(fallbackTimeout)));
        });
    }

    public static boolean isAvailabilityFailure(Throwable error) {
        return error instanceof ModelUnavailable || error instanceof TimeoutException
            || error instanceof CallNotPermittedException;
    }

    public static final class ModelUnavailable extends RuntimeException {
        public ModelUnavailable(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
