package com.example.llmledger.application.gateway;

import com.example.llmledger.domain.preflight.PromptQuote;
import com.example.llmledger.domain.preflight.CostComparison;
import com.example.llmledger.domain.preflight.PromptRules;
import com.example.llmledger.domain.preflight.RoutingOption;
import com.example.llmledger.domain.preflight.RoutingOption.Plan;
import com.example.llmledger.domain.preflight.TaskComplexity;
import com.example.llmledger.domain.preflight.TaskComplexityClassifier;
import com.example.llmledger.domain.pricing.ModelTariff;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
public final class ModelQuotePlanner {
    private final ModelPricingRegistry pricing;
    private final TaskComplexityClassifier classifier = new TaskComplexityClassifier();
    private final CostComparisonCalculator costs = new CostComparisonCalculator();

    public ModelQuotePlanner(ModelPricingRegistry pricing) {
        this.pricing = pricing;
    }

    PromptQuote addOptions(PromptQuote quote, PricedOptimization priced) {
        var tariff = priced.tariff();
        var estimate = quote.estimate();
        var light = priced.lighter();
        boolean eligible = priced.comparison().options().getFirst().selectable();
        var optimized = plan(tariff, quote.structuredOptimizedPrompt(), estimate.optimizedInputTokens(), 1,
            quote.optimizedMaxTokens());
        var original = plan(tariff, quote.originalPrompt(), estimate.originalInputTokens(), 1, quote.originalMaxTokens());
        var cheapest = eligible
            ? plan(light, quote.structuredOptimizedPrompt(), estimate.optimizedInputTokens(), 1, quote.optimizedMaxTokens())
            : optimized;
        var preferred = eligible ? RoutingOption.Id.OPT_1_MODEL_AND_PROMPT : RoutingOption.Id.OPT_2_PROMPT_ONLY;
        return new PromptQuote(quote.quoteId(), quote.originalPrompt(), quote.structuredOptimizedPrompt(),
            quote.originalMaxTokens(), quote.optimizedMaxTokens(), quote.quality(), estimate, quote.feedback(),
            tariff.model(), pricing.version(), priced.complexity(), preferred,
            List.of(new RoutingOption.ModelAndPromptOptimized(cheapest, eligible),
                new RoutingOption.PromptOnlyOptimized(optimized), new RoutingOption.OriginalExecution(original)),
            quote.maskedPromptPreview(), quote.originalPromptFingerprint(),
            priced.comparison());
    }

    PricedOptimization price(String model, PromptOptimization.Candidate candidate) {
        var tariff = pricing.require(model);
        var complexity = classifier.classify(candidate.original(), candidate.originalInputTokens());
        var light = eligibleLighter(tariff, complexity);
        var assessment = costs.assess(tariff, light, candidate.originalInputTokens(), candidate.maxTokens(),
            candidate.optimizedInputTokens(), candidate.result().maxTokens(), candidate.originalReason());
        if (assessment.originalRequired() && !candidate.originalRequired()) {
            candidate = candidate.keepOriginal();
        }
        return new PricedOptimization(candidate, assessment.comparison(), tariff, light, complexity);
    }

    public ReviewOptimization review(String model, String masked, int maxTokens) {
        var candidate = PromptOptimization.propose(masked, maxTokens);
        if (pricing.find(model).isPresent()) {
            var priced = price(model, candidate);
            return new ReviewOptimization(priced.candidate().result(), priced.comparison());
        }
        candidate = candidate.atUniformRate();
        var tariff = "gateway".equals(model) ? pricing.find("gpt-4o").orElse(null) : null;
        if (tariff == null) {
            return new ReviewOptimization(candidate.result(), null);
        }
        var priced = price(tariff.model(), candidate);
        return new ReviewOptimization(priced.candidate().result(), priced.comparison());
    }

    record PricedOptimization(PromptOptimization.Candidate candidate, CostComparison comparison, ModelTariff tariff,
                              ModelTariff lighter, TaskComplexity complexity) {}

    public record ReviewOptimization(PromptRules.Result result, CostComparison comparison) {}

    public Plan plan(ModelTariff tariff, String prompt, int estimatedInput, int messageCount, int maxTokens) {
        // The estimator counts text. Allow additional room for provider message framing.
        int inputBudget = Math.addExact(estimatedInput, Math.multiplyExact(32, messageCount));
        var fallback = lighter(tariff);
        long hold = tariff.estimateHold(inputBudget, maxTokens);
        if (fallback != null) {
            hold = Math.max(hold, fallback.estimateHold(inputBudget, maxTokens));
        }
        return new Plan(tariff.model(), tariff, fallback, prompt, inputBudget, maxTokens, hold);
    }

    private ModelTariff lighter(ModelTariff tariff) {
        String model = switch (tariff.provider()) {
            case OPENAI -> "gpt-4o-mini";
            case ANTHROPIC -> "claude-3-5-haiku";
            case GEMINI -> "gemini-2.5-flash";
        };
        return model.equals(tariff.model()) ? null : pricing.find(model).orElse(null);
    }

    private ModelTariff eligibleLighter(ModelTariff tariff, TaskComplexity complexity) {
        return complexity == TaskComplexity.LOW ? lighter(tariff) : null;
    }
}

