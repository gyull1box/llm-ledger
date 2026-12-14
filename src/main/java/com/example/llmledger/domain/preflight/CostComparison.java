package com.example.llmledger.domain.preflight;

import java.util.List;

public record CostComparison(CostEstimateDetail baselineOriginal, List<OptionCostComparison> options) {
    public CostComparison {
        options = List.copyOf(options);
    }
}
