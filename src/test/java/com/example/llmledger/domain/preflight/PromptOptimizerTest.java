package com.example.llmledger.domain.preflight;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class PromptOptimizerTest {
    private final PromptRules optimizer = new PromptRules();

    @ParameterizedTest
    @CsvSource({
        "긴급 문의는 <PHONE_2>로 연락해 달라고 명시해 주세요!, 긴급 문의 시 <PHONE_2> 연락 안내 필수 포함",
        "증빙을 제출해 달라고 적어 주세요., 증빙 제출 안내 필수 포함",
        "서류를 등록해 달라고 포함해 주세요., 서류 등록 안내 필수 포함",
        "배송 일정을 꼭 체크해야 하고 표로 정리해줘., 배송 일정 필수 확인 및 반영",
        "환불 일정을 꼭 체크해 주세요., 환불 일정 필수 확인 및 반영",
        "마감 시각도 확인해 주세요., 마감 시각도 필수 확인 및 반영",
        "보안 정책을 반영해 주세요., 보안 정책 필수 확인 및 반영",
        "취소 내역은 신경 써 주세요., 취소 내역은 필수 확인 및 반영",
        "변경 요청이 접수되었어요., 변경 요청 접수 건 기준",
        "환불 관련 문의하셨는데., 환불 관련 접수 건 기준",
        "담당자 연락 주셨어요., 담당자 접수 건 기준",
        "안내 문구를 정중하게 작성해 주세요., 안내 문구 정중하게 작성",
        "추가 일정을 부탁드립니다., 추가 일정 반영",
        "금액 검증을 포함하는 것이 필수입니다., 금액 검증을 포함",
        "재시도는 3회 이내입니다., 재시도는 3회 이내",
        "택시는 제외해 주세요., 택시는 제외"
    })
    void normalizesOnlyConstraintEndings(String input, String expected) {
        assertEquals(expected, PromptDetails.requirement(input));
    }

    @Test
    void structuresSeparateArchitectureRequirementsWithoutCopyingOrTruncatingThePurpose() {
        String prompt = "다중 리전 환경에서 PostgreSQL과 Redis 간 데이터 정합성을 보장하기 위한 Transactional Outbox 패턴과 "
            + "멱등성 키 기반 중복 제거 아키텍처를 설계하고 핵심 시퀀스를 작성해 주세요. "
            + "이벤트 재처리 기준은 반드시 포함해 주세요.";
        String optimized = optimizer.analyze(prompt, 800).prompt();
        String[] sections = optimized.split("\n\n### ");

        assertEquals(3, sections.length, optimized);
        assertTrue(sections[0].contains("아키텍처 설계 및 핵심 시퀀스 작성"), optimized);
        assertTrue(sections[1].contains("핵심 시퀀스\n"), optimized);
        assertTrue(sections[1].contains("이벤트 재처리 기준"), optimized);
        String purpose = sections[0].lines().skip(1).findFirst().orElseThrow().substring("- 목적: ".length());
        assertFalse(sections[1].contains(purpose), optimized);
        assertFalse(optimized.contains("핵심 시퀀스를"), optimized);
    }

    @Test
    void extractsCommuteIntentAndUsesTheRankedRouteTemplate() {
        String prompt = optimizer.analyze(
            "집에 가고 싶다. 빨리 가고 싶다. 오후 5시에 퇴근인데 여긴 가상업무단지이고 집은 예시중앙역임. 어떻게 해야 가장 빨리 갈 수 있나",
            800).prompt();

        assertTrue(prompt.startsWith("### 1. 목적 및 대상"));
        assertTrue(prompt.contains("- 출발지: 가상업무단지"));
        assertTrue(prompt.contains("- 도착지: 예시중앙역"));
        assertTrue(prompt.contains("- 출발 시각: 17:00"));
        assertTrue(prompt.contains("퇴근 시간대 (17:00)의 교통 정체와 혼잡도 고려"));
        assertTrue(prompt.contains("불필요한 서론 없이 핵심 결론만 간결하게 제시"));
        assertTrue(prompt.contains("최대 3개 안, 항목별 예상 소요 시간/비용 및 핵심 근거 포함"));
        assertFalse(prompt.contains("싶다"));
        assertEquals(prompt, optimizer.analyze(prompt, 800).prompt());
    }

    @Test
    void extractsTripFieldsInDifferentOrdersWithoutAssumingACommuteForOtherTasks() {
        String route = optimizer.analyze("도착지: 가상도서관\n출발지: 예시마을\n오전 8시 출발. 빠른 경로를 알려줘.", 800).prompt();
        assertTrue(route.contains("- 출발지: 예시마을") && route.contains("- 도착지: 가상도서관"), route);
        assertTrue(route.contains("08:00") && !route.contains("퇴근"), route);
        String other = optimizer.analyze("오후 2시에 시작하는 세션을 비용 기준으로 비교해줘.", 800).prompt();
        assertFalse(other.contains("혼잡도") || other.contains("소요 시간"), other);
        assertFalse(other.contains("비교 비교"), other);
        assertTrue(other.contains("비용") && other.contains("오후 2시"), other);
    }

    @Test
    void extractsDirectRoutesAndKeepsExtraUserConstraints() {
        assertTrue(optimizer.analyze("가상업무단지에서 예시중앙역까지 빠른 경로를 추천해줘.", 800)
            .prompt().contains("- 도착지: 예시중앙역"));
        assertTrue(optimizer.analyze(
            "오후 5시에 퇴근인데 여긴 가상업무단지이고 집은 예시중앙역임. 가장 빨리 갈 수 있나? 택시는 제외해줘.", 800)
            .prompt().contains("- 필수 조건: 택시는 제외"));
    }

    @Test
    void selectsSummaryAndCodeFormatsButRespectsExplicitFormat() {
        assertTrue(optimizer.analyze("안녕하세요. 지난주 회의 자료를 요약해줘. 취소된 안건은 제외해줘.", 600)
            .prompt().contains("최대 5개"));
        assertTrue(optimizer.analyze("코드 에러의 원인을 알려줘. 재현 조건도 포함해줘.", 600)
            .prompt().contains("발생 원인 요약 → 2) 대안별 트레이드오프 비교 → 3) 해결 코드/조치 방안"));
        String explicit = optimizer.analyze("지난주 회의 자료를 표로 요약해줘. 취소된 안건은 제외해줘.", 600).prompt();
        assertTrue(explicit.endsWith("### 3. 출력 형식\n- 형식: 표"));
        assertFalse(explicit.contains("출력 요청:"));
        assertFalse(explicit.contains("표로 요약해줘."));
        assertFalse(explicit.contains("최대 5개"));
    }

    @Test
    void keepsOutputFormatOnlyInItsSectionAndUsesNominalConstraints() {
        String input = "신규 결제 배포 체크리스트를 표로 정리해줘. 정기결제 작업이 겹치면 중복 청구가 걱정이에요. "
            + "실패 시 재시도 기준 포함을 부탁드려요. 운영팀 검토 항목도 포함해줘. 너무 길지 않게 부탁드려요.";
        String output = optimizer.analyze(input, 800).prompt();
        String[] sections = output.split("\n\n### ");

        assertEquals(3, sections.length, output);
        assertTrue(sections[0].contains("신규 결제 배포 체크리스트"), output);
        assertFalse(sections[0].contains("출력 요청"), output);
        assertTrue(sections[1].contains("중복 청구"), output);
        assertTrue(sections[1].contains("재시도 기준 포함"), output);
        assertTrue(sections[1].contains("운영팀 검토 항목"), output);
        assertTrue(sections[1].contains("- 분량 제한: 핵심 항목 10개 이내로 간결하게 요약"), output);
        assertFalse(sections[1].matches("(?s).*(?:걱정이에요|부탁드려요|해줘|너무 길지 않게|포함을).*"), output);
        assertEquals("3. 출력 형식\n- 형식: 표", sections[2]);
    }
}
