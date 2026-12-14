package com.example.llmledger.domain.preflight;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class PromptOptimizerTest {
    private final PromptRules optimizer = new PromptRules();

    @Test
    void extractsCommuteIntentAndUsesTheRankedRouteTemplate() {
        String prompt = optimizer.analyze(
            "집에 가고 싶다. 빨리 가고 싶다. 오후 5시에 퇴근인데 여긴 방배카페골목이고 집은 길음역임. 어떻게 해야 가장 빨리 갈 수 있나",
            800).prompt();

        assertTrue(prompt.startsWith("### 1. 목적 및 대상"));
        assertTrue(prompt.contains("- 출발지: 방배카페골목"));
        assertTrue(prompt.contains("- 도착지: 길음역"));
        assertTrue(prompt.contains("- 출발 시각: 17:00"));
        assertTrue(prompt.contains("퇴근 시간대 (17:00)의 교통 정체와 혼잡도 고려"));
        assertTrue(prompt.contains("불필요한 서론 없이 핵심 결론만 간결하게 제시"));
        assertTrue(prompt.contains("최대 3개 안, 항목별 예상 소요 시간/비용 및 핵심 근거 포함"));
        assertFalse(prompt.contains("싶다"));
        assertEquals(prompt, optimizer.analyze(prompt, 800).prompt());
    }

    @Test
    void extractsDirectRoutesAndKeepsExtraUserConstraints() {
        assertTrue(optimizer.analyze("방배카페골목에서 길음역까지 빠른 경로를 추천해줘.", 800)
            .prompt().contains("- 도착지: 길음역"));
        assertTrue(optimizer.analyze(
            "오후 5시에 퇴근인데 여긴 방배카페골목이고 집은 길음역임. 가장 빨리 갈 수 있나? 택시는 제외해줘.", 800)
            .prompt().contains("- 필수 조건: 택시는 제외"));
    }

    @Test
    void selectsSummaryAndCodeFormatsButRespectsExplicitFormat() {
        assertTrue(optimizer.analyze("안녕하세요. 지난주 회의 자료를 요약해줘.", 600).prompt().contains("최대 5개"));
        assertTrue(optimizer.analyze("코드 에러의 원인을 알려줘.", 600).prompt().contains("발생 원인 요약 → 2) 대안별 트레이드오프 비교 → 3) 해결 코드/조치 방안"));
        String explicit = optimizer.analyze("지난주 회의 자료를 표로 요약해줘.", 600).prompt();
        assertTrue(explicit.contains("표로 요약해줘."));
        assertFalse(explicit.contains("최대 5개"));
    }
}
