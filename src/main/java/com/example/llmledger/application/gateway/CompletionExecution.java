package com.example.llmledger.application.gateway;

import com.example.llmledger.application.gateway.StreamingSettlement.ReservationRejected;
import com.example.llmledger.application.port.CreditReservations;
import com.example.llmledger.application.port.CreditReservations.Decision;
import com.example.llmledger.application.port.PromptQuotes;
import com.example.llmledger.domain.preflight.PromptQuote;
import com.example.llmledger.domain.preflight.RoutingOption;
import com.example.llmledger.domain.preflight.RoutingOption.Id;
import com.example.llmledger.domain.settlement.OptimizationDecision;
import com.example.llmledger.domain.settlement.Settlement.Hold;
import java.util.UUID;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@Service
public final class CompletionExecution {
    private final Gateway legacy;
    private final MeteredGateway metered;
    private final ModelPricingRegistry pricing;
    private final ModelQuotePlanner planner;
    private final PromptQuotes quotes;
    private final CreditReservations reservations;

    public CompletionExecution(Gateway legacy, MeteredGateway metered, ModelPricingRegistry pricing,
                               ModelQuotePlanner planner, PromptQuotes quotes, CreditReservations reservations) {
        this.legacy = legacy;
        this.metered = metered;
        this.pricing = pricing;
        this.planner = planner;
        this.quotes = quotes;
        this.reservations = reservations;
    }

    public long estimateHold(String model, ChatInput masked, int maxTokens) {
        return pricing.find(model)
            .map(rate -> planner.plan(rate, null, metered.inputTokens(masked), masked.messages().size(), maxTokens)
                .estimatedCredits())
            .orElseGet(() -> legacy.estimateHold(masked, maxTokens));
    }

    public Mono<Run> resolve(Command command) {
        return Mono.defer(() -> {
            if (command.quoteId() == null) {
                if (command.optionId() != null || Boolean.TRUE.equals(command.acceptOptimization())) {
                    return Mono.error(new InvalidSelection("quoteId is required for optimization"));
                }
                var tariff = pricing.find(command.model());
                return Mono.just(tariff.map(rate -> {
                    RoutingOption.Plan plan;
                    try (var session = new PiiMaskingSession(command.input(), true)) {
                        plan = planner.plan(rate, null, metered.inputTokens(session.maskedInput()),
                            command.input().messages().size(), command.maxTokens());
                    }
                    return metered(command, plan, command.input(), pricing.version(), 0, new OptimizationDecision.Skipped());
                }).orElseGet(() -> legacy(command, command.input(), command.maxTokens(), new OptimizationDecision.Skipped())));
            }
            return quotes.find(command.userId(), command.quoteId())
                .map(quote -> fromQuote(command, quote))
                .switchIfEmpty(Mono.defer(() -> reservations.recordedOrHeld(command.requestId()).flatMap(found ->
                    Mono.error(new ReservationRejected(found ? Decision.DUPLICATE : Decision.QUOTE_EXPIRED)))));
        });
    }

    private Run fromQuote(Command command, PromptQuote quote) {
        if (command.maxTokens() != quote.originalMaxTokens() || !matchesPrompt(command.input(), quote)
                || quote.requestedModel() != null && !quote.requestedModel().equals(command.model())
                || quote.requestedModel() == null && !command.model().equals("gateway")) {
            throw new ReservationRejected(Decision.CONFLICT);
        }
        var id = command.optionId();
        if (id != null && command.acceptOptimization() != null
                && command.acceptOptimization() != (id != Id.OPT_3_ORIGINAL)) {
            throw new InvalidSelection("selectedOptionId conflicts with acceptOptimization");
        }
        if (id == null) {
            id = Boolean.TRUE.equals(command.acceptOptimization()) ? Id.OPT_2_PROMPT_ONLY : Id.OPT_3_ORIGINAL;
        }
        boolean optimized = id != Id.OPT_3_ORIGINAL;
        var decision = optimized
            ? new OptimizationDecision.Accepted(quote.estimate().originalEstimatedTokens(), Math.max(0, quote.estimate().savedTokens()))
            : new OptimizationDecision.Rejected(quote.estimate().originalEstimatedTokens());
        if (quote.recommendations().isEmpty()) {
            if (id == Id.OPT_1_MODEL_AND_PROMPT) {
                throw new InvalidSelection("This quote does not contain a model downgrade");
            }
            var prompt = optimized ? ChatInput.text(quote.structuredOptimizedPrompt()) : command.input();
            var run = legacy(command, prompt, optimized ? quote.optimizedMaxTokens() : command.maxTokens(), decision);
            return restoreOptimizedOutput(command, quote, optimized, run);
        }

        var option = find(quote, id);
        if (!option.selectable()) {
            throw new InvalidSelection("The selected option is unavailable for this quote");
        }
        long originalHold = find(quote, Id.OPT_3_ORIGINAL).plan().estimatedCredits();
        long savings = Math.max(0, originalHold - option.plan().estimatedCredits());
        var prompt = optimized ? ChatInput.text(option.plan().prompt()) : command.input();
        var run = metered(command, option.plan(), prompt, quote.pricingVersion(), savings, decision);
        return restoreOptimizedOutput(command, quote, optimized, run);
    }

    private static boolean matchesPrompt(ChatInput input, PromptQuote quote) {
        if (quote.originalPromptFingerprint() == null) {
            return input.equals(ChatInput.text(quote.originalPrompt()));
        }
        return input.messages().size() == 1 && input.messages().getFirst().role().equals("user")
            && quote.originalPromptFingerprint().equals(PiiGuardService.fingerprint(input.messages().getFirst().content()));
    }

    private static Run restoreOptimizedOutput(Command command, PromptQuote quote, boolean optimized, Run run) {
        if (!optimized || quote.originalPromptFingerprint() == null) {
            return run;
        }
        var restored = Flux.using(() -> new PiiMaskingSession(command.input(), true),
            session -> session.restore(run.output()), PiiMaskingSession::close);
        return new Run(run.model(), restored);
    }

    private static RoutingOption find(PromptQuote quote, Id id) {
        return quote.recommendations().stream().filter(option -> option.id() == id).findFirst()
            .orElseThrow(() -> new InvalidSelection("Unknown option for this quote"));
    }

    private Run metered(Command command, RoutingOption.Plan plan, ChatInput prompt, String version, long savings,
                       OptimizationDecision decision) {
        var hold = new Hold(command.requestId(), command.userId(), command.hash(), plan.estimatedCredits(),
            decision, command.quoteId());
        return new Run(plan.targetModel(), metered.stream(hold, plan, prompt, command.model(), version, savings, command.cache()));
    }

    private Run legacy(Command command, ChatInput prompt, int maxTokens, OptimizationDecision decision) {
        return new Run(command.model(), legacy.stream(command.requestId(), command.userId(), command.hash(), prompt,
            maxTokens, command.cache(), decision, command.quoteId()));
    }

    public record Command(UUID requestId, UUID userId, String hash, String model, ChatInput input,
                          int maxTokens, boolean cache, UUID quoteId, Id optionId, Boolean acceptOptimization) {}
    public record Run(String model, Flux<String> output) {}

    public static final class InvalidSelection extends RuntimeException {
        public InvalidSelection(String message) {
            super(message);
        }
    }
}

