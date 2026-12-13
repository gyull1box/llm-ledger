package com.example.llmledger.domain.preflight;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class RoutePromptRulesTest {
    @Test
    void turnsInformalCommuteIntoAnActionableInstruction() {
        var input = "집에 가고 싶다. 빨리 가고 싶다. 오후 5시에 퇴근인데 여긴 방배카페골목이고 집은 길음역임. 어떻게 해야 가장 빨리 갈 수 있나";
        var result = new PromptRules().analyze(input, 800);
        assertEquals("""
            ### 1. 목적 및 대상
            - 경로 최적화. 방배카페골목에서 길음역까지 가장 빠른 이동 경로를 추천해줘.

            ### 2. 핵심 제약사항
            - 오후 5시 퇴근 후 출발.

            ### 3. 출력 형식
            - 추천 경로와 예상 소요 시간을 알려줘.
            """.strip(), result.prompt());
    }

    @Test
    void preservesExtraConstraintsWhenTheRoutePatternDoesNotCoverThem() {
        var result = new PromptRules().analyze(
            "오후 5시에 퇴근인데 여긴 방배카페골목이고 집은 길음역임. 가장 빨리 갈 수 있나? 택시는 제외해줘.", 800);
        assertTrue(result.prompt().contains("택시는 제외해줘."));
    }
}