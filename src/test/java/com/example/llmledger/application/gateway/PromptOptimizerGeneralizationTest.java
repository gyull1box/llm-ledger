package com.example.llmledger.application.gateway;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.llmledger.domain.preflight.PromptRules;
import com.example.llmledger.domain.preflight.FeedbackType;
import com.example.llmledger.domain.pricing.LlmProvider;
import com.example.llmledger.domain.pricing.ModelTariff;
import java.util.List;
import org.junit.jupiter.api.Test;

class PromptOptimizerGeneralizationTest {
    private final PromptRules optimizer = new PromptRules();

    @Test
    void keepsTheBuiltInRedisDebuggingExampleStructuredAtTheLegacyTokenRate() {
        String original = "아 진짜 왜 이러지? 지금 Spring WebFlux로 SSE 스트리밍 짰는데 클라이언트가 브라우저 창 닫으면 "
            + "간헐적으로 Redis 잔액 환불이 두 번 실행돼서 마이너스 잔액이 아니라 오히려 돈이 늘어나요. "
            + "AtomicBoolean 써야 할지 Lua Script에서 막아야 할지 원인이랑 해결 코드 좀 알려줘요.";
        var proposed = PromptOptimization.propose(original, 800);
        var affordable = proposed.atUniformRate();

        assertDebugSections(affordable.result().prompt());
        assertEquals(640, proposed.result().maxTokens());
        assertTrue(affordable.result().maxTokens() >= 300 && affordable.result().maxTokens() < 640);
        assertTrue(affordable.estimate().optimizedEstimatedTokens() <= affordable.estimate().originalEstimatedTokens());
    }

    @Test
    void structuresReadmeAuditIntoExecutionEvidenceAndFinalReport() {
        String request = """
            README 니가 다시 읽고 사실여부와 관계없는 내용이 있는지, 글이 흐름에 맞는지, 사용자의 입장에서 가독성있게 들어오는지 다시 확인해줘.
            니가 비교할 내용은 코드, 채팅 기반이 아니라 로컬에 띄운 프로젝트 기반이고 사용자의 눈으로 확인가능한 범위야.
            다시 말하지만 테스트 내용은 빠지지 않게 넣어줘.

            현재 프로젝트의 실제 구현 코드(컨트롤러 경로, 도메인 모델, 테스트 케이스)를 스캔하여,
            위 7가지 섹션(한 줄 요약, 해결 과제, Mermaid 2-Phase 다이어그램, 실제 API 입출력 예시, 아키텍처 트레이드오프 표,
            개발 중 해결한 4가지 트러블슈팅 사례, 로컬 0원 실행 및 테스트 검증 가이드)이 모두 포함된 완성형 README.md를 작성해 주세요.
            """.replace("완성형 README.md", "완성형 " + (char) 96 + "README.md" + (char) 96);
        var result = PromptOptimization.legacyPreview(request, 800);
        String prompt = result.prompt();
        assertTrue(prompt.contains("### 1단계. 로컬 실측과 팩트체크"), prompt);
        assertTrue(prompt.contains("./gradlew test"), prompt);
        assertTrue(prompt.contains("POST /v1/chat/analyze"), prompt);
        assertTrue(prompt.contains("### 2단계. 사용자 관점에서 README.md 재작성"), prompt);
        assertTrue(prompt.contains("실제 API 입출력 예시"), prompt);
        assertTrue(prompt.contains("개발 중 해결한 4가지 트러블슈팅 사례"), prompt);
        assertTrue(prompt.contains("### 3단계. 최종 보고"), prompt);
        assertEquals(prompt, optimizer.analyze(prompt, 800).prompt());
    }

    @Test
    void alsoStructuresAShorterReadmeAuditWithoutAnExplicitOutline() {
        String request = "README.md를 로컬 프로젝트 코드와 실제 API로 다시 검증해서 작성해 주세요. "
            + "테스트 내용과 Mermaid 아키텍처 흐름을 반드시 포함하세요.";
        var result = PromptOptimization.legacyPreview(request, 800);
        assertTrue(result.prompt().contains("### 1단계. 로컬 실측과 팩트체크"), result.prompt());
        assertTrue(result.prompt().contains("### 3단계. 최종 보고"), result.prompt());
    }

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
        for (String part : new String[] {"Spring WebFlux", "SSE", "Redis", "AtomicBoolean", "Lua Script", "2회",
                "브라우저 창을 닫으면 간헐적으로 발생", "중복 실행 발생 원인 요약", "트레이드오프 비교", "수정 코드 예시"}) {
            assertTrue(result.contains(part), result);
        }
        assertFalse(result.contains("아 진짜 왜 이러지"), result);
        assertDebugSections(result);
    }

    @Test
    void optimizesProseAroundFencedCodeAndKeepsTheExactCodeInTheReview() {
        String block = """
            ```java
            public Mono<Void> settle(String key) {
              return redis.opsForValue().get(key).then();
            }
            ```""";
        String original = "안녕하세요! 아래 코드에서 NPE가 나는데 원인 좀 알려주세요.\n" + block + "\n감사합니다.";
        for (var result : List.of(optimizer.analyze(original, 800), PromptOptimization.legacyPreview(original, 800))) {
            String optimized = result.prompt();
            assertFalse(optimized.equals(original), optimized);
            assertFalse(optimized.contains("안녕하세요!"), optimized);
            assertFalse(optimized.contains("감사합니다."), optimized);
            assertTrue(result.feedback().stream().anyMatch(item -> item.type() == FeedbackType.BOILERPLATE_REMOVED));
            assertFalse(result.feedback().stream().anyMatch(item -> item.type() == FeedbackType.ALREADY_OPTIMIZED));
            assertTrue(optimized.startsWith("### 1. 목적 및 대상\n"), optimized);
            assertTrue(optimized.contains("\n### 2. 핵심 제약사항"), optimized);
            assertTrue(optimized.contains("\n### 3. 출력 형식"), optimized);
            assertTrue(optimized.contains("발생 원인 요약"), optimized);
            assertTrue(optimized.endsWith("\n### 대상 코드\n\n" + block), optimized);
            assertEquals(optimized.indexOf(block), optimized.lastIndexOf(block));
            assertEquals(optimized, optimizer.analyze(optimized, 800).prompt());
        }
    }

    @Test
    void preservesMultipleCodeBlocksWithMixedLineEndingsAndLiteralBackticks() {
        String first = "  ```java\r\n\tString fence = \"```\";\r\n\t// JSON $1 \\경로\r\n  ``` ";
        String second = "````sql\n  SELECT '$1';\n````";
        String original = "안녕하세요! NPE 원인 좀 알려주세요.\r\n" + first + "\r\n"
            + "두 번째 코드와 __CODE_BLOCK_0__ 상수의 연관성을 알려주세요.\n" + second + "\n감사합니다.";

        var result = optimizer.compact(original, 800);
        String section = "\n\n### 대상 코드\n\n";
        int codeSection = result.prompt().indexOf(section);
        assertTrue(codeSection > 0, result.prompt());
        String prose = result.prompt().substring(0, codeSection);
        assertTrue(prose.contains("__CODE_BLOCK_0__"), prose);
        assertFalse(prose.contains("형식: JSON"), prose);
        assertFalse(prose.contains("안녕하세요"), prose);
        assertFalse(prose.contains("감사합니다"), prose);
        assertEquals(first + "\n\n" + second, result.prompt().substring(codeSection + section.length()));
    }

    @Test
    void treatsTheMultiRegionSagaAndOutboxRequestAsArchitectureAndCodeGeneration() {
        String source = "안녕하세요! 멀티 리전 환경에서 Redis Cluster와 PostgreSQL 간 분산 트랜잭션 정합성을 보장하기 위한 "
            + "Saga 패턴 및 Outbox 아키텍처 설계와 장애 시나리오별 보상 트랜잭션 코드를 상세히 작성해 주세요. "
            + "장애별 재시도 기준도 반드시 포함해 주세요. 감사합니다.";
        var optimized = optimize(source);
        var compact = optimizer.compact(source, 800).prompt();
        for (String result : List.of(optimized, compact)) {
            String[] sections = result.split("\n\n### ");
            assertEquals(3, sections.length, result);
            assertTrue(sections[0].contains("아키텍처 설계"), result);
            assertTrue(sections[0].contains("보상 트랜잭션 코드 작성"), result);
            assertFalse(sections[0].contains("원인 분석"), result);
            assertFalse(result.contains("비교 검토 대상:"), result);
            assertTrue(sections[1].lines().toList().contains("- 기술 환경: Redis Cluster, PostgreSQL"), result);
            assertTrue(sections[1].contains("정합성(Saga 패턴, Outbox 아키텍처) 및 장애 시나리오별 보상 트랜잭션 코드"), result);
            assertTrue(sections[1].contains("- 설명 수준: 상세히"), result);
            assertFalse(result.contains("작성해 주세요"), result);
            assertFalse(result.contains("감사합니다"), result);
            assertTrue(sections[2].contains("아키텍처 설계 근거"), result);
        }
    }

    @Test
    void requiresExplicitWordingToTreatTwoTechnologiesAsAlternatives() {
        for (String wording : List.of("Redis Cluster vs PostgreSQL", "Redis Cluster와 PostgreSQL 간 차이",
                "Redis Cluster와 PostgreSQL을 비교", "Redis Cluster와 PostgreSQL의 장단점",
                "Redis Cluster와 PostgreSQL 중 어떤", "Redis Cluster를 써야 할지 PostgreSQL을 써야 할지")) {
            var result = optimize(wording + " 알려줘요. 운영 비용도 포함해 주세요.");
            assertTrue(result.contains("- 비교 검토 대상: Redis Cluster vs PostgreSQL"), result);
        }
        var result = optimize("Redis Cluster와 PostgreSQL 연동을 구현해 주세요. 출력에서 고객 식별자는 제외해 주세요.");
        assertFalse(result.contains("비교 검토 대상:"), result);
        assertTrue(result.contains("- 필수 조건: 출력에서 고객 식별자는 제외"), result);
        assertFalse(result.contains("제외해 주세요"), result);
    }

    @Test
    void extractsDebuggingDetailsEvenWhenARepeatedSentenceIsCompressed() {
        String incident = "지금 Spring WebFlux로 SSE 스트리밍 짰는데 클라이언트가 브라우저 창 닫으면 "
            + "간헐적으로 Redis 잔액 환불이 두 번 실행돼서 마이너스 잔액이 아니라 오히려 돈이 늘어나요.";
        String method = " AtomicBoolean 써야 할지 Lua Script에서 막아야 할지 원인이랑 해결 코드 좀 알려줘요.";
        String prompt = incident + " " + incident + method;
        var optimized = optimizer.analyze(prompt, 800);
        var compact = optimizer.compact(prompt, 800);
        assertDebugSections(optimized.prompt());
        assertDebugSections(compact.prompt());
        assertEquals(640, optimized.maxTokens());
        assertEquals(640, compact.maxTokens());
        assertEquals(500, optimizer.analyze(prompt, 500).maxTokens());
        assertEquals(800, optimizer.analyze(prompt + " 해결 코드는 상세히 작성해줘.", 800).maxTokens());
    }

    @Test
    void separatesGenericConditionsAndBothComparisonForms() {
        var result = optimize("근데 Redis 연결이 끊기면 PostgreSQL 저장이 실패해요. "
            + "재시도는 3회 이내로 제한하는 것이 필수예요. "
            + "R2DBC vs JDBC. Docker와 Kubernetes의 장단점도 포함해줘. "
            + "지금 저장 오류의 원인을 알려줘요.");
        String[] sections = result.split("\n\n### ");
        assertEquals("### 1. 목적 및 대상\n- 목적: 저장 오류 원인 분석 및 해결 방안 도출", sections[0], result);
        var constraints = sections[1].lines().toList();
        for (String line : List.of("- 기술 환경: Redis, PostgreSQL, R2DBC, JDBC, Docker, Kubernetes",
                "- 문제 현상: Redis 연결이 끊기면 PostgreSQL 저장이 실패",
                "- 필수 조건: 재시도는 3회 이내로 제한",
                "- 비교 검토 대상: R2DBC vs JDBC", "- 비교 검토 대상: Docker vs Kubernetes")) {
            assertTrue(constraints.contains(line), result);
        }
    }

    private static void assertDebugSections(String result) {
        String[] sections = result.split("\n\n### ");
        assertEquals(3, sections.length, result);
        assertEquals("### 1. 목적 및 대상\n- Spring WebFlux SSE 스트리밍 클라이언트 연결 종료 시 "
            + "중복 환불(이중 적립) 버그 원인 분석 및 해결 방안 도출", sections[0], result);
        assertFalse(sections[0].contains("알려줘요"), result);
        assertFalse(sections[0].contains("늘어나요"), result);
        var constraints = sections[1].lines().toList();
        for (String line : List.of("- 기술 환경: Spring WebFlux, SSE, Redis, AtomicBoolean, Lua Script",
                "- 문제 현상: 클라이언트 강제 종료 시 환불 로직 2회 중복 실행으로 인한 잔액 정합성 오류",
                "- 비교 검토 대상: 애플리케이션 레벨(AtomicBoolean 상태 가드) vs Redis 레벨(Lua Script 멱등성 제어)",
                "- 불필요한 서론 없이 기술적 근본 원인과 해결 코드 중심으로 간결하게 제시")) {
            assertTrue(constraints.contains(line), result);
        }
        assertEquals("3. 출력 형식\n- 1) 중복 실행 발생 원인 요약 → 2) AtomicBoolean vs Lua Script "
            + "트레이드오프 비교 → 3) 수정 코드 예시 순으로 작성", sections[2], result);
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
        var comparison = planner.review("claude-3-7-sonnet", prompt, 800).comparison();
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

    @Test
    void refusesAConfiguredLightModelWhenItWouldReverseTheOptionOrder() {
        var calculator = new CostComparisonCalculator();
        var original = new ModelTariff("original", LlmProvider.OPENAI, 2, 10, 0);
        var expensiveLight = new ModelTariff("light", LlmProvider.OPENAI, 5, 20, 0);
        var comparison = calculator.calculate(original, expensiveLight, 100, 100, 50, 50);
        assertFalse(comparison.options().getFirst().selectable());
        assertEquals(600L, comparison.options().getLast().estimate().totalEstimatedCredits());
    }

    @Test
    void fallsBackWhenOnlyOneExtraCreditWouldBeSpent() {
        var tariff = new ModelTariff("original", LlmProvider.OPENAI, 1, 1, 0);
        var calculator = new CostComparisonCalculator();
        var comparison = calculator.calculate(tariff, null, 10, 50, 11, 50);
        assertEquals(comparison.baselineOriginal(), comparison.options().getLast().estimate());
        assertEquals(0L, comparison.options().getLast().savedCredits());
    }

    @Test
    void preservesAnAlreadyClearPaymentSummaryWithoutInflatingCost() {
        String prompt = "홍길동, 125000원 결제 내용을 요약해줘";
        assertEquals(prompt, optimizer.analyze(prompt, 800).prompt());
        var planner = new ModelQuotePlanner(new ModelPricingRegistry(new ModelPricingProperties("test-v1", List.of(
            new ModelTariff("gpt-4o", LlmProvider.OPENAI, 2500, 10000, 0),
            new ModelTariff("gpt-4o-mini", LlmProvider.OPENAI, 150, 600, 0)))));
        try (var session = new PiiMaskingSession(ChatInput.text(prompt))) {
            String original = session.maskedInput().messages().getFirst().content();
            var review = planner.review("gpt-4o", original, 800);
            assertEquals(original, review.result().prompt());
            assertEquals(800, review.result().maxTokens());
            assertFalse(review.result().prompt().contains("###"));
            assertFalse(review.result().prompt().contains("- 형식:"));
            assertTrue(review.result().feedback().stream().anyMatch(item -> item.type() == FeedbackType.ALREADY_OPTIMIZED));
            var comparison = review.comparison();
            for (var option : comparison.options()) {
                assertTrue(option.estimate().totalEstimatedCredits() <= comparison.baselineOriginal().totalEstimatedCredits());
                assertEquals(0L, option.savedCredits());
            }
        }
    }

    @Test
    void extractsNamedFormatsWithoutCopyingTheSummaryRequestIntoTheFormatSection() {
        String task = "지난 분기 운영위원회 회의에서 확정한 출시 일정과 담당자의 인수인계 내용을 요약해줘. "
            + "취소된 일정은 제외해줘.";
        String implicit = formatSection(optimizer.analyze(task, 800).prompt());
        assertEquals("### 3. 출력 형식\n- 구성: 핵심 요약 불릿 포인트 (최대 5개 항목)", implicit);
        String explicit = formatSection(optimizer.analyze(task + " 승인 날짜와 결과를 JSON으로 정리해줘.", 800).prompt());
        assertEquals("### 3. 출력 형식\n- 형식: JSON", explicit);
    }

    private static String formatSection(String prompt) {
        return prompt.substring(prompt.indexOf("### 3. 출력 형식"));
    }

    private String optimize(String original) {
        try (var session = new PiiMaskingSession(ChatInput.text(original))) {
            return optimizer.analyze(session.maskedInput().messages().getFirst().content(), 800).prompt();
        }
    }
}
