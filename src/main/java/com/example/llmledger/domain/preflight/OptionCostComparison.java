package com.example.llmledger.domain.preflight;

public record OptionCostComparison(RoutingOption.Id optionId, boolean selectable, CostEstimateDetail estimate,
                                   long savedCredits, String savingRate, String savingBreakdown) {}
