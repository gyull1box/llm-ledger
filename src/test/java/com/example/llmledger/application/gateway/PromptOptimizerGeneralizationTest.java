package com.example.llmledger.application.gateway;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.llmledger.domain.preflight.PromptRules;
import com.example.llmledger.domain.pricing.LlmProvider;
import com.example.llmledger.domain.pricing.ModelTariff;
import java.util.List;
import org.junit.jupiter.api.Test;

class PromptOptimizerGeneralizationTest {
    private final PromptRules optimizer = new PromptRules();

    @Test
    void masksRefundDataBeforePruningAndKeepsRequiredTiming() {
        var result = optimize("안녕하세요 너무 급해서요! 방금 고객 김철수(010-9876-5432, 계좌 110-123-456789)님이 "
            + "이중 결제됐다고 화내시는데, 환불 처리 안내 문자 초안 좀 정중하게 써주세요. "
            + "아 그리고 영업일 기준 3일 걸린다는 말 꼭 넣어야 해요. 감사합니다!");
        for (String part : new String[] {"<NAME_1>", "<PHONE_1>", "<ACCOUNT_1>", "이중 결제", "영업일 기준 3일",
                "정중하게", "즉시 활용 가능한 초안 1건"}) {
            assertTrue(result.contains(part), result);
        }
        for (String removed : new String[] {"안녕하세요", "너무 급해서요", "감사합니다", "김철수", "010-9876-5432", "110-123-456789"}) {
            assertFalse(result.contains(removed), result);
        }
    }

    @Test
    void keepsDebuggingDetailsAndUsesTheDebugFormat() {
        var result = optimize("아 진짜 왜 이러지? 지금 Spring WebFlux로 SSE 스트리밍 짰는데 클라이언트가 브라우저 창 닫으면 "
            + "간헐적으로 Redis 잔액 환불이 두 번 실행돼서 마이너스 잔액이 아니라 오히려 돈이 늘어나요. "
            + "AtomicBoolean 써야 할지 Lua Script에서 막아야 할지 원인이랑 해결 코드 좀 알려줘요.");
        for (String part : new String[] {"Spring WebFlux", "SSE", "Redis", "AtomicBoolean", "Lua Script", "두 번",
                "브라우저 창 닫으면", "발생 원인 요약", "대안별 트레이드오프", "해결 코드/조치 방안"}) {
            assertTrue(result.contains(part), result);
        }
        assertFalse(result.contains("아 진짜 왜 이러지"), result);
        String[] sections = result.split("\n\n### ");
        assertTrue(sections[0].endsWith("- 목적: Spring WebFlux SSE 스트리밍의 클라이언트 연결 종료 시 Redis 중복 환불 원인 분석 및 해결 방안 도출"), result);
        assertFalse(sections[0].contains("알려줘요"), result);
        assertFalse(sections[0].contains("늘어나요"), result);
        assertTrue(sections[1].contains("- 기술 환경: Spring WebFlux, SSE, Redis, AtomicBoolean, Lua Script"), result);
        assertTrue(sections[1].contains("- 문제 현상: 클라이언트 연결 종료 시 환불이 중복 실행되어 잔액이 증가함"), result);
        assertTrue(sections[1].contains("- 비교 검토 대상: AtomicBoolean vs Lua Script"), result);
        assertTrue(sections[1].contains("- 답변 범위: 불필요한 서론 없이 핵심 결론만 간결하게 제시"), result);
    }

    @Test
    void keepsCommuteConditionsAndAddsRankedComparison() {
        var result = optimize("집에 가고 싶다. 빨리 가고 싶다. 오후 5시에 퇴근인데 여긴 방배카페골목이고 집은 길음역임. "
            + "어떻게 해야 가장 빨리 갈 수 있나");
        for (String part : new String[] {"방배카페골목", "길음역", "오후 5시", "퇴근 시간대", "교통 정체", "최대 3개 안", "불필요한 서론 없이 핵심 결론만 간결하게 제시"}) {
            assertTrue(result.contains(part), result);
        }
        assertFalse(result.contains("싶다"), result);
    }

    @Test
    void lowersCostThroughOutputLimitsEvenWhenStructuredHeadersIncreaseInputTokens() {
        String prompt = "온보딩 회의의 공유 사항을 요약해줘. QA 일정과 담당자 인수인계를 포함해줘. "
            + "불필요한 서론은 제외해줘. 결과는 3개 항목 이내로 정리해줘.";
        var optimized = optimizer.analyze(prompt, 800);
        var planner = new ModelQuotePlanner(new ModelPricingRegistry(new ModelPricingProperties("test-v1", List.of(
            new ModelTariff("claude-3-7-sonnet", LlmProvider.ANTHROPIC, 3000, 15000, 300),
            new ModelTariff("claude-3-5-haiku", LlmProvider.ANTHROPIC, 800, 4000, 80)))));
        var comparison = planner.previewComparison("claude-3-7-sonnet", prompt, 800, optimized);
        var baseline = comparison.baselineOriginal();
        var lowerModel = comparison.options().getFirst();
        var sameModel = comparison.options().getLast();

        assertTrue(optimized.prompt().contains("불필요한 서론"));
        assertEquals(256, optimized.maxTokens());
        assertTrue(sameModel.estimate().inputTokens() > baseline.inputTokens());
        assertTrue(sameModel.estimate().inputEstimatedCredits() > baseline.inputEstimatedCredits());
        assertTrue(sameModel.estimate().outputEstimatedCredits() < baseline.outputEstimatedCredits());
        assertTrue(sameModel.estimate().totalEstimatedCredits() < baseline.totalEstimatedCredits());
        assertTrue(lowerModel.estimate().totalEstimatedCredits() < sameModel.estimate().totalEstimatedCredits());
        for (var option : comparison.options()) {
            assertEquals(baseline.totalEstimatedCredits() - option.estimate().totalEstimatedCredits(), option.savedCredits());
            assertTrue(Double.parseDouble(option.savingRate().replace("%", "")) > 0.0);
        }
    }

    private String optimize(String original) {
        try (var session = new PiiMaskingSession(ChatInput.text(original))) {
            return optimizer.analyze(session.maskedInput().messages().getFirst().content(), 800).prompt();
        }
    }
}
