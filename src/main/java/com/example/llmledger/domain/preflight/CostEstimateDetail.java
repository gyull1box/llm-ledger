package com.example.llmledger.domain.preflight;

import java.math.BigDecimal;

public record CostEstimateDetail(String model, int inputTokens, int outputTokens,
                                 long inputEstimatedCredits, long outputEstimatedCredits, long totalEstimatedCredits,
                                 BigDecimal inputEstimatedCostUSD, BigDecimal outputEstimatedCostUSD,
                                 BigDecimal totalEstimatedCostUSD) {}
