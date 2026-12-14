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
    void separatesIncidentFactsFromDistressAndUrgency() {
        String input = "아 진짜 큰일 났어요 ㅠㅠ 배포하자마자 주문 API에서 반복적으로 오류가 발생하고 고객 문의 폭주하는데 어떡하죠? "
            + "오전 10시까지는 잘 됐는데 왜 이러는지 모르겠어요. 빨리 좀 봐주세요!";
        verify(input, 800, quote -> {
            assertFeedback(quote, FeedbackType.BOILERPLATE_REMOVED);
            assertContains(quote, "배포 직후 주문 API 오류 원인 분석", "반복 발생", "고객 문의 폭주", "오전 10시까지 정상 동작");
            assertNoFragments(quote, "큰일", "ㅠ", "어떡", "모르겠", "봐주세요", "고려 사항:");
        });
    }

    @Test
    void keepsIncidentIdentifiersAndDeadlinesWhenRemovingAppeals() {
        verify("큰일났습니다! ㅜㅜ 결제 오류가 3회 발생했습니다. 17시까지 <ORDER_1> 확인 필수. 빨리 좀 봐 주세요!", 800, quote -> {
            assertFeedback(quote, FeedbackType.BOILERPLATE_REMOVED);
            assertContains(quote, "결제 오류", "3회", "17시까지", "<ORDER_1>");
            assertNoFragments(quote, "큰일", "ㅜ", "봐 주세요");
        });
    }

    @Test
    void distinguishesFailedPriorAttemptsFromNewDrafts() {
        String input = "앞서 안내한 대로 해도 여전히 안 되네요. "
            + "불필요한 설명 말고 동작하는 코드로 다시 작성해 주세요. 답답하네요.\n"
            + "```java\nint read(String input) { return Integer.parseInt(input); }\n```";
        verify(input, 800, quote -> {
            assertFeedback(quote, FeedbackType.BOILERPLATE_REMOVED);
            assertContains(quote, "목적: 실행 가능한 코드로 재작성", "이전 안내 적용 후에도 동일 증상 지속",
                "불필요한 설명 제외", "형식: 코드", "return Integer.parseInt(input);");
            assertNoFragments(quote, "초안 작성", "답답", "안 되네요", "작성해 주세요", "고려 사항:");
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "이거 왜 안 되는지 찾아줘.", "안녕하세요! 오류가 나요. 도와주세요.",
        "이전에 알려준 대로 해도 여전히 안 되네요. 돌아가는 코드로 다시 짜주세요.",
        "아무리 해도 안 됩니다. 어떻게 해야 하나요?", "정리해줘. 알아서.", "이거 좀 해결해줘"
    })
    void leavesUnderspecifiedRequestsAndAllPricesUnchanged(String input) {
        verify(input, 800, quote -> {
            assertFeedback(quote, FeedbackType.BROAD_REQUEST, FeedbackType.MISSING_CONSTRAINTS);
            if (input.contains("코드")) {
                var guides = quote.feedback().stream().filter(item -> item.type() == FeedbackType.GUIDE_EXAMPLE)
                    .map(PromptQuote.Feedback::message).toList();
                assertTrue(guides.stream().anyMatch(text -> text.startsWith("환경: ")));
                assertTrue(guides.stream().anyMatch(text -> text.startsWith("최근 변경점: ")));
            }
            assertEquals(input, quote.structuredOptimizedPrompt());
            assertEquals(800, quote.optimizedMaxTokens());
            assertEquals(0, quote.estimate().savedTokens());
            assertEquals(Id.OPT_3_ORIGINAL, quote.recommendedOptionId());
            assertFalse(quote.recommendations().getFirst().selectable());
            for (var option : quote.costComparison().options()) {
                assertEquals(quote.costComparison().baselineOriginal(), option.estimate());
                assertEquals(0, option.savedCredits());
                assertEquals("0.0%", option.savingRate());
            }
        });
    }

    @Test
    void extractsExceptionFromLogsWithoutTreatingEllipsesAsPromptSentences() {
        String type = "application/x-www-form-urlencoded;charset=UTF-8";
        String input = "이거 왜 안 되는지 찾아줘.\n[2026-01-01 00:00:01.123] INFO ... (초기화 로그) ...\n"
            + "[2026-01-01 00:00:02.456] ERROR web.Resolver - Resolved [org.springframework.web."
            + "HttpMediaTypeNotSupportedException: Content-Type '" + type + "' is not supported] "
            + "... (하단 150줄의 내부 스택 트레이스)";
        verify(input, 800, quote -> {
            assertContains(quote, "목적: HttpMediaTypeNotSupportedException 원인 분석", "00:00:02.456",
                "Content-Type '" + type + "' is not supported", "수정");
            assertNoFragments(quote, "고려 사항:", "초기화 로그", "스택 트레이스", "이거 왜", "트레이드오프");
        });
    }

    @Test
    void keepsRealLogMessagesStackFramesAndMaskedValues() {
        String input = "원인을 알려주세요. 재시도 금지.\n[2026-01-01 10:03:00] INFO retry=0\n"
            + "[2026-01-01 10:04:00] ERROR java.io.IOException: 요청 실패 ... test@example.org\n"
            + "    at demo.Client.send(Client.java:17)\nCaused by: java.net.SocketTimeoutException: timeout";
        verify(input, 800, quote -> {
            assertFeedback(quote, FeedbackType.PII_MASKED_WARNING);
            assertContains(quote, "재시도 금지", "INFO retry=0", "IOException", "요청 실패 ... <EMAIL_1>",
                "demo.Client.send(Client.java:17)", "Caused by: java.net.SocketTimeoutException");
            assertNoFragments(quote, "test@example.org", "고려 사항: [");
        });
    }

    private static void assertNoFragments(PromptQuote quote, String... fragments) {
        for (String fragment : fragments) {
            assertFalse(quote.structuredOptimizedPrompt().contains(fragment), quote.structuredOptimizedPrompt());
        }
    }

    @Test
    void cleansAndMasksTheShortMonthlySettlementLookup() {
        String input = "안녕하세요! 너무 급해서 그런데요, 고객 연락처 010-0000-0000이고 차량번호 000나0000인 건 "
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
        String input = "방금 고객님(이메일 refund@example.com, 계좌 000-000-000000)이 이중 출금됐다고 문의하셨습니다. "
            + "영업일 기준 3일 내 환불된다는 안내 메일 초안 정중하게 작성해줘.";
        verify(input, 800, quote -> {
            assertFeedback(quote, FeedbackType.PII_MASKED_WARNING);
            assertContains(quote, "<EMAIL_1>", "<ACCOUNT_1>", "영업일 기준 3일", "활용 가능한 초안");
            assertFalse(quote.structuredOptimizedPrompt().contains("refund@example.com"));
            assertFalse(quote.structuredOptimizedPrompt().contains("000-000-000000"));
        });
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void extractsTheNpeConditionAndPreservesTheFencedCode(boolean escapedLineBreaks) {
        String fence = "\u0060".repeat(3);
        String lineBreak = escapedLineBreaks ? "\\n" : "\n";
        String code = String.join(lineBreak, fence + "java", "public Mono<Long> release(String key) {",
            "  return redisTemplate.opsForValue().increment(key, 100L);", "}", fence);
        String input = "아 진짜 미치겠네 NPE가 반복됩니다. WebFlux 코드에서 클라이언트 연결 종료 시 발생하는 오류의 원인을 알려주세요."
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
        String input = "안녕하세요! 고객사명: 가상자동차, 차량번호 000허0000의 정산 원인과 Redis 로그를 알려주세요. 감사합니다.";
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
