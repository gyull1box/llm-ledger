package com.example.llmledger.application.gateway;

import com.example.llmledger.domain.preflight.PromptQuote;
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

    public ModelQuotePlanner(ModelPricingRegistry pricing) {
        this.pricing = pricing;
    }

    public PromptQuote addOptions(PromptQuote quote, String requestedModel) {
        var tariff = pricing.require(requestedModel);
        var estimate = quote.estimate();
        var complexity = classifier.classify(quote.originalPrompt(), estimate.originalInputTokens());
        var light = lighter(tariff);
        boolean eligible = complexity == TaskComplexity.LOW && light != null;
        var optimized = plan(tariff, quote.structuredOptimizedPrompt(), estimate.optimizedInputTokens(), 1,
            quote.optimizedMaxTokens());
        var original = plan(tariff, quote.originalPrompt(), estimate.originalInputTokens(), 1, quote.originalMaxTokens());
        var cheapest = eligible
            ? plan(light, quote.structuredOptimizedPrompt(), estimate.optimizedInputTokens(), 1, quote.optimizedMaxTokens())
            : optimized;
        var preferred = eligible ? RoutingOption.Id.OPT_1_MODEL_AND_PROMPT : RoutingOption.Id.OPT_2_PROMPT_ONLY;
        return new PromptQuote(quote.quoteId(), quote.originalPrompt(), quote.structuredOptimizedPrompt(),
            quote.originalMaxTokens(), quote.optimizedMaxTokens(), quote.quality(), estimate, quote.feedback(),
            requestedModel, pricing.version(), complexity, preferred,
            List.of(new RoutingOption.ModelAndPromptOptimized(cheapest, eligible),
                new RoutingOption.PromptOnlyOptimized(optimized), new RoutingOption.OriginalExecution(original)),
            quote.maskedPromptPreview(), quote.originalPromptFingerprint());
    }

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
}

