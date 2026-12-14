package com.example.llmledger.application.gateway;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.llmledger.domain.preflight.FeedbackType;
import com.example.llmledger.domain.preflight.PromptQuote;
import com.example.llmledger.domain.preflight.PromptRules;
import com.example.llmledger.domain.preflight.RoutingOption.Id;
import com.example.llmledger.domain.preflight.TaskComplexity;
import com.example.llmledger.domain.pricing.LlmProvider;
import com.example.llmledger.domain.pricing.ModelTariff;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

class ComprehensivePreflightVerificationTest {
    private static final UUID USER = UUID.randomUUID();
    private static final Duration TIMEOUT = Duration.ofSeconds(5);
    private final PromptPreflight preflight = new PromptPreflight((user, input) -> Mono.empty(),
        (user, quote) -> Mono.empty(), new ModelQuotePlanner(new ModelPricingRegistry(
            new ModelPricingProperties("test-v1", List.of(
                new ModelTariff("gpt-4o", LlmProvider.OPENAI, 2500, 10000, 1250),
                new ModelTariff("gpt-4o-mini", LlmProvider.OPENAI, 150, 600, 75))))));

    @Test
    void cleansAndMasksTheShortMonthlySettlementLookup() {
        String input = "안녕하세요! 너무 급해서 그런데요, 고객 연락처 010-5555-8888이고 차량번호 123나4567인 건 "
            + "이번 달 정산 내역 좀 빨리 조회해 주세요. 감사합니다!";
        verify(input, 800, quote -> {
            assertEquals("고객 연락처 <PHONE_1>이고 차량번호 <CAR_NUMBER_1>인 건 이번 달 정산 내역 조회해 주세요.",
                quote.structuredOptimizedPrompt());
            assertFeedback(quote, FeedbackType.PII_MASKED_WARNING, FeedbackType.BOILERPLATE_REMOVED,
                FeedbackType.ALREADY_OPTIMIZED);
            assertTrue(promptCost(quote) < baselineCost(quote));
        });
    }

    @Test
    void structuresTheReleaseChecklistAndLimitsTheEstimate() {
        String input = "이번 주 금요일까지 신규 구독 결제 오픈해야 하는데 팀원들이랑 QA팀도 같이 볼 배포 체크리스트 좀 만들어줘. "
            + "기존 정기결제 배치랑 동시에 돌면 데이터 꼬일 수 있으니까 그거 꼭 체크해야 하고 표로 깔끔하게 정리해줘. "
            + "너무 길지 않게 부탁해.";
        verify(input, 800, quote -> {
            assertFeedback(quote, FeedbackType.MISSING_CONSTRAINTS, FeedbackType.CONTEXT_REORDERED);
            assertContains(quote, "### 1.", "### 2.", "### 3.", "금요일", "QA팀", "동시에", "형식: 표");
            assertTrue(promptCost(quote) < baselineCost(quote));
        });
    }

    @Test
    void keepsRefundTimingInTheAnonymizedDraftRequest() {
        String input = "방금 고객님(이메일 user.kim@example.com, 계좌 110-456-789012)이 이중 출금됐다고 문의하셨습니다. "
            + "영업일 기준 3일 내 환불된다는 안내 메일 초안 정중하게 작성해줘.";
        verify(input, 800, quote -> {
            assertFeedback(quote, FeedbackType.PII_MASKED_WARNING);
            assertContains(quote, "<EMAIL_1>", "<ACCOUNT_1>", "영업일 기준 3일", "활용 가능한 초안");
            assertFalse(quote.structuredOptimizedPrompt().contains("user.kim@example.com"));
            assertFalse(quote.structuredOptimizedPrompt().contains("110-456-789012"));
        });
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void extractsTheNpeConditionAndPreservesTheFencedCode(boolean escapedLineBreaks) {
        String fence = "\u0060".repeat(3);
        String lineBreak = escapedLineBreaks ? "\\n" : "\n";
        String code = String.join(lineBreak, fence + "java", "public Mono<Long> release(String key) {",
            "  return redisTemplate.opsForValue().increment(key, 100L);", "}", fence);
        String input = "아 진짜 미치겠네 왜 NPE가 자꾸 터지죠? 아래 WebFlux 코드에서 클라이언트 끊길 때 터지는 원인 좀 알려주세요."
            + lineBreak + code + lineBreak + " \t 감사합니다.  ";
        verify(input, 800, quote -> {
            assertFeedback(quote, FeedbackType.BOILERPLATE_REMOVED);
            assertContains(quote, "원인 분석 및 해결 방안 도출", "기술 환경: WebFlux, Redis, Java",
                "핵심 상황: 클라이언트 연결 종료 시 NPE 발생", "### 대상 코드\n\n" + code);
            assertTrue(quote.structuredOptimizedPrompt().endsWith(code));
            for (String noise : List.of("아 진짜", "미치겠네", "감사합니다", "- 요청 맥락:")) {
                assertFalse(quote.structuredOptimizedPrompt().contains(noise), quote.structuredOptimizedPrompt());
            }
        });
    }

    @Test
    void comparesTheNamedLockApproaches() {
        String input = "대규모 트래픽 환경에서 분산 락 구현할 때 Redis Redisson 방식이랑 DB 비관적 락 방식의 "
            + "장단점 비교해서 우리 정산 시스템에 어떤 걸 쓰는 게 좋을지 추천해줘.";
        verify(input, 800, quote -> {
            assertContains(quote, "비교 및 추천", "비교 검토 대상: Redis Redisson vs DB 비관적 락", "정산 시스템");
            assertFalse(quote.structuredOptimizedPrompt().contains("아키텍처 설계 및 구현 코드 작성"));
        });
    }

    @Test
    void keepsTheFlagshipForComplexArchitectureWithoutInventingAComparison() {
        String input = "멀티 리전 환경에서 Redis와 PostgreSQL 간 최종적 일관성을 보장하기 위한 Transactional Outbox 패턴과 "
            + "Dead Letter Queue 기반 장애 복구 아키텍처를 설계하고 핵심 코드 구조를 작성해 주세요.";
        verify(input, 800, quote -> {
            assertEquals(TaskComplexity.HIGH, quote.complexity());
            assertEquals(Id.OPT_2_PROMPT_ONLY, quote.recommendedOptionId());
            assertEquals("gpt-4o", quote.recommendations().get(1).plan().targetModel());
            assertContains(quote, "아키텍처 설계", "Transactional Outbox", "Dead Letter Queue");
            assertFeedback(quote, FeedbackType.CONTEXT_REORDERED);
            assertFalse(quote.structuredOptimizedPrompt().contains("비교 검토 대상"));
        });
    }

    @Test
    void preservesExistingHeadingsAndCosts() {
        String input = """
            ### 목적
            PostgreSQL pgvector HNSW 인덱스 m 및 ef_construction 파라미터 튜닝 가이드
            ### 제약
            서론 없이 마크다운 표로만 요약""";
        verify(input, 800, quote -> {
            assertEquals(input, quote.structuredOptimizedPrompt());
            assertFeedback(quote, FeedbackType.ALREADY_OPTIMIZED);
            assertEquals(baselineCost(quote), promptCost(quote));
        });
    }

    @Test
    void costFallbackOnlyDiscardsStructure() {
        String input = "안녕하세요! 고객사명: 가상자동차, 차량번호 123허4567의 정산 원인과 Redis 로그를 알려주세요. 감사합니다.";
        verify(input, 50, quote -> {
            assertEquals("고객사명: <ORG_1>, 차량번호 <CAR_NUMBER_1>의 정산 원인과 Redis 로그를 알려주세요.",
                quote.structuredOptimizedPrompt());
            assertFeedback(quote, FeedbackType.PII_MASKED_WARNING, FeedbackType.BOILERPLATE_REMOVED,
                FeedbackType.ALREADY_OPTIMIZED);
        });
    }

    @Test
    void treatsLookupAsThePrimaryActionWhenDraftIsTheObject() {
        var rules = new PromptRules();
        var prepared = rules.clean(rules.protect("지난주 배포 공지 메일 초안을 검색해줘."));
        assertEquals(PromptRules.Intent.SUMMARY_EXTRACT, rules.classify(prepared, 30).intent());
    }

    private void verify(String input, int maxTokens, java.util.function.Consumer<PromptQuote> check) {
        StepVerifier.create(preflight.analyze(USER, input, maxTokens, "gpt-4o")).assertNext(quote -> {
            assertTrue(promptCost(quote) <= baselineCost(quote));
            assertFalse(quote.structuredOptimizedPrompt().contains("- 요청 맥락:"));
            check.accept(quote);
        }).expectComplete().verify(TIMEOUT);
    }

    private static void assertFeedback(PromptQuote quote, FeedbackType... expected) {
        var feedback = quote.feedback().stream().map(PromptQuote.Feedback::type).toList();
        assertTrue(feedback.containsAll(List.of(expected)), feedback.toString());
    }

    private static void assertContains(PromptQuote quote, String... fragments) {
        var prompt = quote.structuredOptimizedPrompt();
        for (String fragment : fragments) {
            assertTrue(prompt.contains(fragment), () -> "Missing " + fragment + " in " + prompt);
        }
    }

    private static long baselineCost(PromptQuote quote) {
        return quote.costComparison().baselineOriginal().totalEstimatedCredits();
    }

    private static long promptCost(PromptQuote quote) {
        return quote.costComparison().options().getLast().estimate().totalEstimatedCredits();
    }
}
