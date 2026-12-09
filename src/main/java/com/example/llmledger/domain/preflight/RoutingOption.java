package com.example.llmledger.domain.preflight;

import com.example.llmledger.domain.pricing.ModelTariff;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "optionId")
@JsonSubTypes({
    @JsonSubTypes.Type(value = RoutingOption.ModelAndPromptOptimized.class, name = "OPT_1_MODEL_AND_PROMPT"),
    @JsonSubTypes.Type(value = RoutingOption.PromptOnlyOptimized.class, name = "OPT_2_PROMPT_ONLY"),
    @JsonSubTypes.Type(value = RoutingOption.OriginalExecution.class, name = "OPT_3_ORIGINAL")
})
public sealed interface RoutingOption {
    enum Id { OPT_1_MODEL_AND_PROMPT, OPT_2_PROMPT_ONLY, OPT_3_ORIGINAL }

    record ModelAndPromptOptimized(Plan plan, boolean selectable) implements RoutingOption {}
    record PromptOnlyOptimized(Plan plan) implements RoutingOption {}
    record OriginalExecution(Plan plan) implements RoutingOption {}

    record Plan(String targetModel, ModelTariff tariff, ModelTariff fallbackTariff,
                String prompt, int inputBudget, int maxTokens, long estimatedCredits) {}

    Plan plan();

    default boolean selectable() {
        return true;
    }

    default Id id() {
        return switch (this) {
            case ModelAndPromptOptimized ignored -> Id.OPT_1_MODEL_AND_PROMPT;
            case PromptOnlyOptimized ignored -> Id.OPT_2_PROMPT_ONLY;
            case OriginalExecution ignored -> Id.OPT_3_ORIGINAL;
        };
    }
}

