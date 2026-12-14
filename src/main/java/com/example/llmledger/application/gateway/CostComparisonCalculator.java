package com.example.llmledger.application.gateway;

import com.example.llmledger.domain.preflight.CostComparison;
import com.example.llmledger.domain.preflight.CostEstimateDetail;
import com.example.llmledger.domain.preflight.OptionCostComparison;
import com.example.llmledger.domain.preflight.RoutingOption.Id;
import com.example.llmledger.domain.pricing.ModelTariff;
import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;

public final class CostComparisonCalculator {
    // One catalog credit is one billionth of a US dollar.
    private static final int USD_SCALE = 9;

    public CostComparison calculate(ModelTariff original, ModelTariff lighter, int originalInputTokens,
                                    int originalMaxTokens, int optimizedInputTokens, int optimizedMaxTokens) {
        return assess(original, lighter, originalInputTokens, originalMaxTokens, optimizedInputTokens, optimizedMaxTokens, null)
            .comparison();
    }

    Assessment assess(ModelTariff original, ModelTariff lighter, int originalInputTokens, int originalMaxTokens,
                      int optimizedInputTokens, int optimizedMaxTokens, String originalReason) {
        var baseline = estimate(original, originalInputTokens, originalMaxTokens);
        if (optimizedInputTokens < 0 || optimizedMaxTokens < 0) {
            throw new IllegalArgumentException("Invalid token counts");
        }
        if (originalReason != null || !fits(original, optimizedInputTokens, optimizedMaxTokens, baseline.totalEstimatedCredits())) {
            String reason = originalReason == null ? PromptOptimization.ALREADY_OPTIMIZED : originalReason;
            return new Assessment(new CostComparison(baseline, List.of(
                new OptionCostComparison(Id.OPT_1_MODEL_AND_PROMPT, false, baseline, 0, "0.0%", reason),
                new OptionCostComparison(Id.OPT_2_PROMPT_ONLY, true, baseline, 0, "0.0%", reason))), true);
        }
        var promptOnly = estimate(original, optimizedInputTokens, optimizedMaxTokens);
        var modelAndPrompt = lighter == null || !fits(lighter, optimizedInputTokens, optimizedMaxTokens, promptOnly.totalEstimatedCredits())
            ? new OptionCostComparison(Id.OPT_1_MODEL_AND_PROMPT, false, null, 0, "0.0%", lighter == null
                ? "이 요청에는 경량 모델 전환을 적용할 수 없습니다." : "경량 모델의 예상 비용이 프롬프트 최적화 비용보다 높습니다.")
            : option(Id.OPT_1_MODEL_AND_PROMPT, baseline, estimate(lighter, optimizedInputTokens, optimizedMaxTokens),
                promptOnly.totalEstimatedCredits());
        return new Assessment(new CostComparison(baseline, List.of(modelAndPrompt,
            option(Id.OPT_2_PROMPT_ONLY, baseline, promptOnly, promptOnly.totalEstimatedCredits()))), false);
    }

    // Compare before multiplying so a candidate above the valid baseline cannot overflow.
    private static boolean fits(ModelTariff tariff, int inputTokens, int outputTokens, long budget) {
        return inputTokens <= budget / tariff.inputUnitPrice()
            && outputTokens <= (budget - inputTokens * tariff.inputUnitPrice()) / tariff.outputUnitPrice();
    }

    record Assessment(CostComparison comparison, boolean originalRequired) {}

    private static CostEstimateDetail estimate(ModelTariff tariff, int inputTokens, int outputTokens) {
        long total = tariff.estimateHold(inputTokens, outputTokens);
        long input = Math.multiplyExact(tariff.inputUnitPrice(), inputTokens);
        long output = Math.multiplyExact(tariff.outputUnitPrice(), outputTokens);
        return new CostEstimateDetail(tariff.model(), inputTokens, outputTokens, input, output, total,
            BigDecimal.valueOf(input, USD_SCALE), BigDecimal.valueOf(output, USD_SCALE),
            BigDecimal.valueOf(total, USD_SCALE));
    }

    private static OptionCostComparison option(Id id, CostEstimateDetail baseline, CostEstimateDetail option,
                                                long promptOnlyCredits) {
        long saved = Math.max(0, baseline.totalEstimatedCredits() - option.totalEstimatedCredits());
        String rate = percent(saved, baseline.totalEstimatedCredits());
        int inputDelta = option.inputTokens() - baseline.inputTokens();
        int outputDelta = option.outputTokens() - baseline.outputTokens();
        String output = outputDelta < 0
            ? "출력 제한으로 상한 " + percent(-outputDelta, baseline.outputTokens()) + " 축소"
            : "출력 상한 유지";
        String model = id == Id.OPT_1_MODEL_AND_PROMPT
            ? String.format(Locale.ROOT, "모델 변경 %s → %s (동일 토큰 기준 비용 %+,d 크레딧)",
                baseline.model(), option.model(), option.totalEstimatedCredits() - promptOnlyCredits)
            : "모델 유지 (" + option.model() + ")";
        String breakdown = String.format(Locale.ROOT, "%s (입력 %+,d, 출력 %+,d 토큰) · %s",
            output, inputDelta, outputDelta, model);
        return new OptionCostComparison(id, true, option, saved, rate, breakdown);
    }

    private static String percent(long numerator, long denominator) {
        double rate = denominator == 0 ? 0.0 : numerator * 100.0 / denominator;
        return String.format(Locale.ROOT, "%.1f%%", rate);
    }
}
