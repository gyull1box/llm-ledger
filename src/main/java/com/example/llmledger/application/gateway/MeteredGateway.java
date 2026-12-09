package com.example.llmledger.application.gateway;

import com.example.llmledger.application.port.CreditReservations;
import com.example.llmledger.application.port.LlmProviderAdapter;
import com.example.llmledger.application.port.LlmProviderAdapter.StreamEvent;
import com.example.llmledger.application.port.PromptEmbeddings;
import com.example.llmledger.application.port.ResponseCache;
import com.example.llmledger.domain.preflight.RoutingOption.Plan;
import com.example.llmledger.domain.pricing.LlmProvider;
import com.example.llmledger.domain.pricing.ModelTariff;
import com.example.llmledger.domain.settlement.ModelCharge;
import com.example.llmledger.domain.settlement.Settlement;
import com.example.llmledger.domain.settlement.Settlement.Hold;
import com.example.llmledger.domain.settlement.Settlement.Outcome;
import com.example.llmledger.domain.settlement.Settlement.Pricing;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.timelimiter.TimeLimiter;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tokenizer.JTokkitTokenCountEstimator;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@Service
public final class MeteredGateway {
    private static final Logger LOG = LoggerFactory.getLogger(MeteredGateway.class);
    private static final Duration CACHE_TIMEOUT = Duration.ofSeconds(1);
    private final Map<LlmProvider, LlmProviderAdapter> adapters;
    private final Map<LlmProvider, ModelRouter> routers = new ConcurrentHashMap<>();
    private final Duration primaryTimeout;
    private final Duration fallbackTimeout;
    private final StreamingSettlement settlement;
    private final PromptEmbeddings embeddings;
    private final ResponseCache cache;
    private final JTokkitTokenCountEstimator tokenizer = new JTokkitTokenCountEstimator();

    public MeteredGateway(CreditReservations reservations, List<LlmProviderAdapter> adapters,
                          PromptEmbeddings embeddings, ResponseCache cache,
                          @Value("${gateway.primary-timeout}") Duration primaryTimeout,
                          @Value("${gateway.fallback.timeout}") Duration fallbackTimeout) {
        this.adapters = adapters.stream().collect(Collectors.toUnmodifiableMap(LlmProviderAdapter::provider, Function.identity()));
        this.primaryTimeout = primaryTimeout;
        this.fallbackTimeout = fallbackTimeout;
        this.settlement = new StreamingSettlement(reservations);
        this.embeddings = embeddings;
        this.cache = cache;
    }

    public int inputTokens(ChatInput input) {
        return input.messages().stream().mapToInt(turn -> tokenizer.estimate(turn.content())).sum();
    }

    public Flux<String> stream(Hold hold, Plan plan, ChatInput input, String requestedModel,
                               String version, long savedCredits, boolean cacheAllowed) {
        return PiiGuardService.protect(input, cacheAllowed, (masked, allowCache) ->
            streamMasked(hold, plan, masked, requestedModel, version, savedCredits, allowCache));
    }

    private Flux<String> streamMasked(Hold hold, Plan plan, ChatInput input, String requestedModel,
                                      String version, long savedCredits, boolean cacheAllowed) {
        var charge = new ChargeContext(requestedModel, version, savedCredits);
        return settlement.execute(hold, () -> {
            var primary = new Route(plan.tariff(), Pricing.Source.PRIMARY);
            var state = new AtomicReference<>(new Meter(primary, 0, null, false));
            int promptTokens = inputTokens(input);
            var output = Flux.defer(() -> route(hold, plan, input, version, cacheAllowed, () -> {
                    // Validate provider totals before exposing normal completion or storing a response.
                    var meter = state.get();
                    if (meter.cost(true, promptTokens) > hold.reservedCredits()) {
                        throw new IllegalStateException("Provider usage exceeded the reserved amount");
                    }
                }, state, charge))
                .takeUntilOther(Mono.delay(Duration.ofSeconds(570))
                    .then(Mono.error(new ModelRouter.ModelUnavailable("Request exceeded holding window", null))));
            return new StreamingSettlement.Execution(output, outcome -> {
                var meter = state.getAndUpdate(previous -> new Meter(
                    previous.route(), previous.delivered(), previous.usage(), true));
                boolean completed = outcome instanceof Outcome.Completed;
                long credits = meter.cost(completed, promptTokens);
                return snapshot(hold, outcome, meter, credits, charge);
            });
        });
    }

    private Flux<String> route(Hold hold, Plan plan, ChatInput input, String version, boolean cacheAllowed,
                               Runnable validate, AtomicReference<Meter> state, ChargeContext charge) {
        if (!cacheAllowed || input.messages().size() != 1 || !input.messages().getFirst().role().equals("user")) {
            return emit(generate(plan, input), hold, plan, state, charge).concatWith(validated(validate));
        }
        String prompt = input.messages().getFirst().content();
        String namespace = "metered:" + version + ":" + plan.targetModel() + ":" + plan.maxTokens();
        return embeddings.vector(prompt)
            .map(vector -> new ResponseCache.Key(hold.userId(), namespace, embeddings.modelId(), hold.requestHash(), vector))
            .onErrorResume(error -> cacheUnavailable("embedding", error))
            .map(Optional::of).defaultIfEmpty(Optional.empty())
            .flatMapMany(candidate -> {
                if (candidate.isEmpty()) {
                    return emit(generate(plan, input), hold, plan, state, charge).concatWith(validated(validate));
                }
                var key = candidate.orElseThrow();
                return cache.find(key).timeout(CACHE_TIMEOUT)
                .onErrorResume(error -> cacheUnavailable("lookup", error))
                .filter(text -> !text.isEmpty() && tokenizer.estimate(text) <= plan.maxTokens())
                .flatMapMany(text -> {
                    var rate = new ModelTariff(plan.targetModel(), plan.tariff().provider(), 1, 1, 0);
                    var event = new Routed(new Route(rate, Pricing.Source.CACHE), new StreamEvent.Text(text));
                    return emit(Flux.just(event), hold, plan, state, charge).concatWith(validated(validate));
                })
                .switchIfEmpty(Flux.defer(() -> {
                    var text = new StringBuilder();
                    return emit(generate(plan, input), hold, plan, state, charge)
                        .doOnNext(text::append)
                        .concatWith(validated(validate))
                        .concatWith(Mono.defer(() -> text.isEmpty() || state.get().route().source() == Pricing.Source.FALLBACK
                            ? Mono.empty() : cache.store(key, text.toString()).timeout(CACHE_TIMEOUT)
                                .onErrorResume(error -> cacheUnavailable("write", error)).then(Mono.empty())));
                }));
            });
    }

    private static Mono<String> validated(Runnable validate) {
        return Mono.fromRunnable(validate);
    }

    private Flux<String> emit(Flux<Routed> events, Hold hold, Plan plan, AtomicReference<Meter> state,
                              ChargeContext charge) {
        return events.concatMap(routed -> {
            int delta = routed.event() instanceof StreamEvent.Text text ? tokenizer.estimate(text.value()) : 0;
            var meter = state.updateAndGet(previous -> previous.admit(routed, delta, plan.maxTokens(), hold.reservedCredits()));
            if (!meter.closed() && routed.event() instanceof StreamEvent.Text text) {
                var partial = snapshot(hold, new Outcome.Failed(), meter, meter.cost(false, 0), charge);
                return settlement.handoff(text.value(), partial);
            }
            return Mono.empty();
        }, 0);
    }

    private static Settlement snapshot(Hold hold, Outcome outcome, Meter meter, long credits, ChargeContext charge) {
        var tariff = meter.route().tariff();
        var pricing = new Pricing(meter.route().source(), charge.version(), tariff.model(), tariff.outputUnitPrice());
        return new Settlement(hold, outcome, meter.delivered(), credits, pricing,
            new ModelCharge(charge.requestedModel(), tariff, charge.savedCredits()));
    }

    private record ChargeContext(String requestedModel, String version, long savedCredits) {}

    private Flux<Routed> generate(Plan plan, ChatInput input) {
        var primary = new Route(plan.tariff(), Pricing.Source.PRIMARY);
        var fallback = plan.fallbackTariff();
        return routers.computeIfAbsent(primary.tariff().provider(), this::router)
            .routeEvents(() -> events(primary, input, plan.maxTokens()), routed -> routed.event() instanceof StreamEvent.Text,
                error -> fallback == null ? Flux.error(error)
                    : events(new Route(fallback, Pricing.Source.FALLBACK), input, plan.maxTokens()));
    }

    private Flux<Routed> events(Route route, ChatInput input, int maxTokens) {
        var adapter = adapters.get(route.tariff().provider());
        return adapter.stream(new LlmProviderAdapter.Request(route.tariff().model(), input, maxTokens))
            .map(event -> new Routed(route, event));
    }

    private ModelRouter router(LlmProvider provider) {
        var breaker = CircuitBreaker.of(provider.code(), CircuitBreakerConfig.custom().slidingWindowSize(10)
            .minimumNumberOfCalls(4).failureRateThreshold(50).waitDurationInOpenState(Duration.ofSeconds(15))
            .ignoreException(error -> !ModelRouter.isAvailabilityFailure(error)).build());
        return new ModelRouter(breaker, TimeLimiter.of(primaryTimeout), TimeLimiter.of(fallbackTimeout));
    }

    private static <T> Mono<T> cacheUnavailable(String operation, Throwable error) {
        LOG.warn("Metered cache {} unavailable: {}", operation, error.getClass().getSimpleName());
        return Mono.empty();
    }

    private record Route(ModelTariff tariff, Pricing.Source source) {}
    private record Routed(Route route, StreamEvent event) {}

    private record Meter(Route route, long delivered, StreamEvent.Usage usage, boolean closed) {
        Meter admit(Routed event, int delta, int maxTokens, long heldCredits) {
            if (closed) {
                return this;
            }
            if (delivered > 0 && !route.equals(event.route())) {
                throw new IllegalStateException("Cannot switch tariffs after output");
            }
            long tokens = Math.addExact(delivered, delta);
            if (tokens > maxTokens || event.route().tariff().cost(0, 0, tokens) > heldCredits) {
                throw new IllegalStateException("Output exceeded reserved token budget");
            }
            StreamEvent.Usage latest = event.event() instanceof StreamEvent.Usage updated ? updated
                : route.equals(event.route()) ? usage : null;
            return new Meter(event.route(), tokens, latest, false);
        }

        long cost(boolean completed, int estimatedInput) {
            if (delivered == 0) {
                return 0;
            }
            if (completed && usage != null) {
                return route.tariff().cost(usage.inputTokens(), usage.cachedInputTokens(), usage.outputTokens());
            }
            return route.tariff().cost(completed ? estimatedInput : 0, 0, delivered);
        }
    }
}

