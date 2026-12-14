package com.example.llmledger.adapter.in.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.llmledger.application.gateway.PromptPreflight;
import com.example.llmledger.application.gateway.ModelPricingProperties;
import com.example.llmledger.application.gateway.ModelPricingRegistry;
import com.example.llmledger.application.gateway.ModelQuotePlanner;
import com.example.llmledger.application.port.PromptHistory;
import com.example.llmledger.domain.preflight.FeedbackType;
import com.example.llmledger.domain.preflight.PromptQuote;
import com.example.llmledger.domain.preflight.RoutingOption.Id;
import com.example.llmledger.domain.preflight.TaskComplexity;
import com.example.llmledger.domain.pricing.LlmProvider;
import com.example.llmledger.domain.pricing.ModelTariff;
import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;

class PromptAnalysisControllerTest {
    private static final UUID USER = UUID.randomUUID();
    private final AtomicReference<PromptQuote> stored = new AtomicReference<>();

    @Test
    void compressesVerbosePromptAndReturnsStoredQuoteAndSimilarCacheId() {
        String background = "신규 정산 모듈을 배포하기 전에 배치 실행 시간, 작업 의존성과 데이터 불일치 가능성을 점검해야 합니다.";
        String prompt = "안녕하세요. " + (background + " ").repeat(4) + "검토 절차를 정리해 주세요. 감사합니다.";

        var quote = analyze(prompt, 1500, (user, input) -> {
            assertEquals(USER, user);
            assertEquals(prompt, input);
            return Mono.just(new PromptHistory.Match(42, 0.94));
        });

        assertEquals(prompt, quote.originalPrompt());
        String requirement = "신규 정산 모듈 배포 전 배치 실행 시간, 작업 의존성과 데이터 불일치 가능성 점검 필수";
        assertFalse(quote.structuredOptimizedPrompt().contains(background));
        assertEquals(1, quote.structuredOptimizedPrompt().split(java.util.regex.Pattern.quote(requirement), -1).length - 1);
        assertEquals(1, quote.structuredOptimizedPrompt().split("데이터 불일치", -1).length - 1);
        assertFalse(quote.structuredOptimizedPrompt().contains("안녕하세요"));
        assertTrue(quote.estimate().savedInputTokens() > 0);
        assertTrue(quote.quality().after() > quote.quality().before());
        assertTrue(types(quote).containsAll(List.of(FeedbackType.BOILERPLATE_REMOVED, FeedbackType.REDUNDANCY_DETECTED)));
        var history = quote.feedback().stream().filter(item -> item.type() == FeedbackType.SIMILAR_HISTORY_WARNING)
            .findFirst().orElseThrow();
        assertEquals(42L, history.cacheId());
        assertEquals(0.94, history.similarity());
        assertEquals(quote, stored.get());
    }

    @Test
    void reordersChecklistAndLowersBudgetAfterApplyingConcreteLimit() {
        var quote = analyze("너무 길지 않게 해줘. 표로 정리해줘. 신규 고객 상담 AI 배포 체크리스트 만들어줘. "
            + "기존 검색 인덱스 작업과의 충돌을 확인해줘. 운영팀과 QA팀이 볼거야.",
            1500, (user, input) -> Mono.empty());

        assertTrue(types(quote).containsAll(List.of(FeedbackType.MISSING_CONSTRAINTS, FeedbackType.CONTEXT_REORDERED)));
        var prompt = quote.structuredOptimizedPrompt();
        int purpose = prompt.indexOf("### 1. 목적 및 대상");
        int constraints = prompt.indexOf("### 2. 핵심 제약사항");
        int format = prompt.indexOf("### 3. 출력 형식");
        assertTrue(purpose >= 0 && purpose < constraints && constraints < format);
        assertTrue(prompt.substring(purpose, constraints).contains("QA팀"));
        assertTrue(prompt.substring(purpose, constraints).contains("신규 고객 상담 AI"));
        assertTrue(prompt.substring(constraints, format).contains("기존 검색 인덱스 작업과의 충돌"));
        assertTrue(prompt.substring(constraints, format).contains("- 분량 제한: 핵심 항목 10개 이내로 간결하게 요약"));
        assertEquals("### 3. 출력 형식\n- 형식: 표", prompt.substring(format));
        assertEquals(800, quote.optimizedMaxTokens());
        assertTrue(quote.estimate().savedTokens() > 0);
    }

    @Test
    void asksForContextInsteadOfReducingTheBudgetOfAnUnspecifiedRequest() {
        var quote = analyze("정리해줘. 알아서.", 1500, (user, input) -> Mono.empty());

        assertTrue(types(quote).containsAll(List.of(FeedbackType.BROAD_REQUEST, FeedbackType.MISSING_CONSTRAINTS)));
        assertEquals(1500, quote.optimizedMaxTokens());
        assertEquals(quote.originalPrompt(), quote.structuredOptimizedPrompt());
        assertEquals(0, quote.estimate().savedTokens());
        assertTrue(quote.feedback().stream().anyMatch(item -> item.message().contains("원문")));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "로그인 기능 만들어줘", "장바구니 구현해 줘", "회원 관리 API 개발해 주세요.",
        "파일 업로드 코드를 짜줘", "Spring Boot로 알림 기능 구현해줘.", "코드 작성 부탁드립니다.",
        "새 프로젝트입니다. 검색 기능을 만들어 주세요. 알아서 잘 부탁해요.",
        "자바로 코드 하나 짜줄 수 있을까요?", "로그인 기능 만들어줘\n배경: 사내 관리 화면에서 운영 담당자가 사용할 기능입니다.",
        "Spring Boot 기반 결제 기능 만들어줘."
    })
    void asksForImplementationContextBeforeAnyBudgetOrModelChange(String prompt) {
        for (int budget : List.of(50, 800)) {
            var quote = meteredAnalysis(prompt, budget);
            assertTrue(types(quote).containsAll(List.of(FeedbackType.BROAD_REQUEST, FeedbackType.MISSING_CONSTRAINTS)), prompt);
            assertFalse(types(quote).contains(FeedbackType.CONTEXT_REORDERED));
            assertEquals(prompt, quote.structuredOptimizedPrompt());
            assertEquals(budget, quote.optimizedMaxTokens());
            assertEquals(0, quote.estimate().savedTokens());
            assertEquals(Id.OPT_3_ORIGINAL, quote.recommendedOptionId());
            var guides = quote.feedback().stream().filter(item -> item.type() == FeedbackType.GUIDE_EXAMPLE)
                .map(PromptQuote.Feedback::message).toList();
            var expected = new java.util.ArrayList<>(List.of("배경", "환경", "범위", "입출력", "예외 처리"));
            if (prompt.contains("Spring Boot") || prompt.contains("자바")) expected.remove("환경");
            if (prompt.contains("배경:")) expected.remove("배경");
            assertEquals(expected, guides.stream().map(line -> line.substring(0, line.indexOf(':'))).toList());
            assertFalse(guides.stream().anyMatch(guide -> guide.contains("첨부한 자료")));
            for (var option : quote.costComparison().options()) {
                assertEquals(quote.costComparison().baselineOriginal(), option.estimate());
                assertEquals(0L, option.savedCredits());
                assertEquals("0.0%", option.savingRate());
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "로그인 기능 만들어줘. 이메일과 비밀번호를 입력받아 인증에 성공하면 세션을 발급해 주세요.",
        "로그인 기능을 만들어줘. 5회 실패 시 30분 동안 계정을 잠가줘.",
        "Java로 정수 배열을 받아 중복을 제거하는 함수를 작성해 주세요. 입력 순서는 유지해 주세요.",
        "로그인 기능 안내 메일을 작성해 주세요. 고객센터 문의처는 꼭 포함해 주세요."
    })
    void keepsScopedImplementationAndDocumentationRequestsEligible(String prompt) {
        var quote = meteredAnalysis(prompt, 800);
        assertFalse(types(quote).contains(FeedbackType.BROAD_REQUEST), quote.feedback().toString());
        assertTrue(types(quote).contains(FeedbackType.CONTEXT_REORDERED), quote.structuredOptimizedPrompt());
    }

    @ParameterizedTest
    @ValueSource(strings = {"출입증 발급 모듈을 추가하고 싶어요.", "자료 이관 스크립트 좀 작성해 줘.", "재고 알림 봇을 만들고 싶습니다."})
    void asksOnlyAboutMissingInformationWithoutGuessingTheStack(String task) {
        for (String prompt : List.of(task + "\n환경: Kotlin과 Ktor", "환경: Kotlin과 Ktor\n" + task)) {
            var quote = meteredAnalysis(prompt, 800);
            assertTrue(types(quote).contains(FeedbackType.BROAD_REQUEST), prompt);
            var guides = quote.feedback().stream().filter(item -> item.type() == FeedbackType.GUIDE_EXAMPLE)
                .map(PromptQuote.Feedback::message).toList();
            assertTrue(guides.stream().anyMatch(line -> line.startsWith("입출력: ")));
            assertFalse(guides.stream().anyMatch(line -> line.startsWith("환경: ") || line.contains("Java 25")));
            var incomplete = meteredAnalysis(prompt + "\n" + String.join("\n", guides), 800);
            assertTrue(types(incomplete).contains(FeedbackType.BROAD_REQUEST));
            assertTrue(incomplete.costComparison().options().stream().allMatch(option -> option.savedCredits() == 0));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"사진 분류 모듈", "계약 조회 API", "자산 이관 스크립트"})
    void preservesContextWhenTheTaskNameAndOrderChange(String subject) {
        String task = subject + "을 만들고 싶어요.";
        String condition = "입출력: 문서 번호를 받아 보유 여부를 반환해 주세요.";
        String restriction = "예외 처리: 미등록 건은 404를 반환해 주세요.";
        for (var prompt : List.of(task + "\n" + condition + "\n" + restriction, restriction + "\n" + condition + "\n" + task)) {
            var quote = meteredAnalysis(prompt, 800);
            String result = quote.structuredOptimizedPrompt();
            assertTrue(result.contains("목적: " + subject + " 구현"), result);
            assertTrue(result.contains("문서 번호") && result.contains("404") && result.contains("구현 코드"), result);
            assertFalse(result.contains("싶어요") || result.contains("초안") || result.contains("로그인"), result);
            assertEquals(1, result.split("404", -1).length - 1);
            assertTrue(quote.feedback().stream().anyMatch(f -> f.type() == FeedbackType.CONTEXT_REORDERED
                && f.message().contains("입출력") && f.message().contains("예외 처리")));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"회원 갱신 기능을 추가해 줘.", "계약 연장 모듈을 만들어 줘.", "CSV 내려받기 API를 구현해 줘."})
    void separatesTheRequestedFeatureFromItsBehavior(String task) {
        String behavior = "사용자가 버튼을 클릭하면 메일을 발송해 주세요.";
        String subject = task.replaceFirst("[을를].*$", "");
        for (String input : List.of(task + " " + behavior, behavior + " " + task)) {
            var quote = meteredAnalysis(input, 800);
            String result = quote.structuredOptimizedPrompt();
            assertTrue(result.contains("- 목적: " + subject + " 구현"), result);
            assertEquals(1, result.split("메일", -1).length - 1, result);
            assertTrue(result.contains("구현 코드") && !result.contains("문제 현상:"), result);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"로그인 기능 만들어줘.", "정산 내역 조회 API 만들어줘."})
    void acceptsBehaviorAddedAfterTheFirstReview(String feature) {
        var result = meteredAnalysis(feature + "\n입출력: JSON 요청을 받아 처리 결과와 식별자를 반환해 주세요."
            + "\n예외 처리: 필수 입력값이 빠지면 해당 항목과 오류 메시지를 반환해 주세요.", 800);
        assertFalse(types(result).contains(FeedbackType.BROAD_REQUEST));
        assertTrue(result.structuredOptimizedPrompt().contains("구현 코드"), result.structuredOptimizedPrompt());
        assertTrue(result.structuredOptimizedPrompt().contains("식별자"));
        assertTrue(result.structuredOptimizedPrompt().contains("- 예외 처리: 필수 입력값"));
        assertFalse(result.structuredOptimizedPrompt().contains("형식: JSON"));
        assertFalse(result.structuredOptimizedPrompt().contains("초안"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"이거 왜 안 돼요?", "주문 조회 SQL 짜줘"})
    void offersEditableGuidesWithoutChargingForThem(String prompt) {
        var quote = meteredAnalysis(prompt, 50);
        var reason = prompt.contains("SQL") ? FeedbackType.COST_GUARD : FeedbackType.BROAD_REQUEST;
        assertTrue(types(quote).contains(reason));
        var examples = quote.feedback().stream().filter(item -> item.type() == FeedbackType.GUIDE_EXAMPLE)
            .map(PromptQuote.Feedback::message).toList();
        for (var category : List.of("범위", "조건", "대상", "요청")) {
            assertTrue(examples.stream().anyMatch(example -> example.startsWith(category + ": ")));
        }
        assertEquals(prompt, quote.structuredOptimizedPrompt());
        assertEquals(quote.estimate().originalInputTokens(), quote.estimate().optimizedInputTokens());
        assertEquals(50, quote.optimizedMaxTokens());
        for (var option : quote.costComparison().options()) {
            assertEquals(quote.costComparison().baselineOriginal(), option.estimate());
            assertEquals(0L, option.savedCredits());
            assertEquals("0.0%", option.savingRate());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "신입 온보딩 작성해줘", "주간 회의록 정리해줘", "주문 조회 SQL 짜줘",
        "NullPointerException 원인 알려줘", "고객 사과 메일 초안 써줘", "Redis 캐시 전략 추천해줘"
    })
    void keepsShortPromptsWithinTheBaselineAtOrdinaryAndVerySmallBudgets(String prompt) {
        var shortQuote = meteredAnalysis(prompt, 800);
        assertTrue(shortQuote.estimate().originalInputTokens() <= 25);
        assertFalse(shortQuote.structuredOptimizedPrompt().contains("###"));
        if (!prompt.equals("주문 조회 SQL 짜줘")) {
            assertEquals(prompt, shortQuote.structuredOptimizedPrompt());
            assertEquals(800, shortQuote.optimizedMaxTokens());
            assertTrue(types(shortQuote).contains(FeedbackType.ALREADY_OPTIMIZED));
        } else {
            assertTrue(shortQuote.structuredOptimizedPrompt().startsWith("[요청] " + prompt));
            assertEquals(400, shortQuote.optimizedMaxTokens());
        }

        var limitedQuote = meteredAnalysis(prompt, 50);
        assertEquals(prompt, limitedQuote.structuredOptimizedPrompt());
        assertEquals(50, limitedQuote.optimizedMaxTokens());
        assertTrue(types(limitedQuote).contains(FeedbackType.ALREADY_OPTIMIZED));
        assertFalse(limitedQuote.recommendations().getFirst().selectable());
        for (var option : limitedQuote.costComparison().options()) {
            assertEquals(0L, option.savedCredits());
            assertEquals("0.0%", option.savingRate());
            assertEquals(limitedQuote.costComparison().baselineOriginal(), option.estimate());
        }
        assertEquals(prompt, limitedQuote.recommendations().get(1).plan().prompt());
        assertEquals(50, limitedQuote.recommendations().get(1).plan().maxTokens());

        for (var quote : List.of(shortQuote, limitedQuote)) {
            long baseline = quote.costComparison().baselineOriginal().totalEstimatedCredits();
            var options = quote.costComparison().options();
            long promptOnly = options.getLast().estimate().totalEstimatedCredits();
            assertTrue(promptOnly <= baseline);
            var modelAndPrompt = options.getFirst().estimate();
            if (modelAndPrompt != null) {
                assertTrue(modelAndPrompt.totalEstimatedCredits() <= promptOnly);
            }
            assertTrue(options.stream().allMatch(option -> option.savedCredits() >= 0));
        }
    }

    private PromptQuote meteredAnalysis(String prompt, int maxTokens) {
        return client((user, input) -> Mono.empty())
            .post().uri("/v1/chat/analyze").header("X-User-Id", USER.toString())
            .contentType(MediaType.APPLICATION_JSON)
            .bodyValue(Map.of("prompt", prompt, "model", "gpt-4o", "max_tokens", maxTokens))
            .exchange().expectStatus().isOk().expectBody(PromptQuote.class).returnResult().getResponseBody();
    }

    @Test
    void structuresTheCompleteArchitectureSentenceWithoutDuplicationAndKeepsTheFlagship() {
        String prompt = "다중 리전 환경에서 PostgreSQL과 Redis 간 데이터 정합성을 보장하기 위한 Transactional Outbox 패턴과 "
            + "멱등성 키 기반 중복 제거 아키텍처를 설계하고 핵심 시퀀스를 작성해 주세요.";
        var quote = meteredAnalysis(prompt, 800);

        String optimized = quote.structuredOptimizedPrompt();
        assertTrue(optimized.contains("아키텍처 설계 및 핵심 시퀀스 작성"), optimized);
        assertTrue(optimized.contains("Transactional Outbox 패턴"), optimized);
        assertTrue(optimized.contains("멱등성 키 기반 중복 제거"), optimized);
        assertFalse(optimized.contains(prompt));
        assertFalse(optimized.contains("핵심 시퀀스를"));
        assertTrue(types(quote).contains(FeedbackType.CONTEXT_REORDERED));
        assertTrue(quote.costComparison().options().getLast().savedCredits() > 0);
        assertEquals(TaskComplexity.HIGH, quote.complexity());
        assertEquals(Id.OPT_2_PROMPT_ONLY, quote.recommendedOptionId());
        assertEquals("gpt-4o", quote.recommendations().get(1).plan().targetModel());
        assertFalse(quote.recommendations().getFirst().selectable());
    }

    @Test
    void structuresTheSingleSentenceKafkaComparisonWithoutRaisingCost() {
        String prompt = "Kafka와 Redis Stream 중에서 대용량 정산 이벤트 처리용 메시지 브로커로 어떤 걸 선택하는 게 좋을지 "
            + "처리량과 유실 방지 관점에서 장단점 비교해줘.";
        var quote = meteredAnalysis(prompt, 800);
        String optimized = quote.structuredOptimizedPrompt();

        assertTrue(optimized.contains("목적: 대용량 정산 이벤트 처리용 메시지 브로커 비교 및 추천"), optimized);
        assertTrue(optimized.contains("비교 검토 대상: Kafka vs Redis Stream"), optimized);
        assertTrue(optimized.contains("비교 기준: 처리량과 유실 방지"), optimized);
        assertFalse(optimized.contains(prompt));
        assertTrue(quote.costComparison().options().getLast().savedCredits() > 0);
    }

    @Test
    void masksVehicleNumberAndKeepsTheClearLookupWithinTheOriginalCost() {
        var quote = meteredAnalysis("고객명이 예시인이고 차량번호 00가0000의 비용 정보 3402020원을 검색해줘", 800);
        String masked = "고객명이 예시인이고 차량번호 <CAR_NUMBER_1>의 비용 정보 3402020원을 검색해줘";
        assertEquals(masked, quote.maskedPromptPreview());
        assertEquals(masked, quote.structuredOptimizedPrompt());
        assertTrue(types(quote).containsAll(List.of(FeedbackType.PII_MASKED_WARNING, FeedbackType.ALREADY_OPTIMIZED)));
        assertEquals(quote.costComparison().baselineOriginal(), quote.costComparison().options().getLast().estimate());
    }

    @Test
    void normalizesRefundInstructionsWithoutLosingMaskedContactsOrTheDeadline() {
        String prompt = "방금 고객님이 이메일 test.user@example.com 이랑 계좌 000-000-000000 보내주셨어요. "
            + "영업일 기준 2일 안에 환불 입금된다는 안내 문자 정중하게 써주세요. "
            + "급한 문의는 대표번호 1588-0000으로 연락 달라고 꼭 넣어주세요.";
        var quote = meteredAnalysis(prompt, 800);
        String result = quote.structuredOptimizedPrompt();
        String constraints = result.split("\n\n### ")[1];
        assertTrue(types(quote).contains(FeedbackType.PII_MASKED_WARNING));
        assertTrue(constraints.contains("- 조건: 급한 문의 시 대표번호 <PHONE_1> 연락 안내 필수 포함\n"), result);
        assertTrue(constraints.contains("영업일 기준 2일 안에 환불 입금 안내 문자 정중하게 작성\n"), result);
        assertTrue(constraints.contains("이메일 <EMAIL_1> 및 계좌 <ACCOUNT_1> 접수 건 기준\n"), result);
        for (String token : List.of("<EMAIL_1>", "<ACCOUNT_1>", "<PHONE_1>")) {
            assertEquals(1, result.split(token, -1).length - 1, result);
        }
        for (String removed : List.of("넣어주세요", "써주세요", "주셨어요", "달라고", "test.user@example.com",
                "000-000-000000", "1588-0000")) {
            assertFalse(result.contains(removed), result);
        }
        assertTrue(quote.costComparison().options().getLast().savedCredits() > 0);
    }

    @Test
    void masksTheServiceNumberAndPlacesEachInterruptionNoticeDetailOnce() {
        String prompt = "오늘 새벽 2시부터 4시까지 DB 인덱스 재구성 작업 때문에 결제 서비스가 일시 중단됩니다. "
            + "고객센터 문의 폭주하지 않게 앱 공지사항 문구 정중하게 작성해 주세요. 문의처는 1588-0000 입니다.";
        var quote = meteredAnalysis(prompt, 800);

        assertEquals(prompt.replace("1588-0000", "<PHONE_1>"), quote.maskedPromptPreview());
        assertTrue(types(quote).contains(FeedbackType.PII_MASKED_WARNING));
        assertEquals("""
            ### 1. 목적 및 대상
            - 목적: 결제 서비스 일시 중단 안내 앱 공지사항 초안 작성

            ### 2. 핵심 제약사항 (필수 반영)
            - 작업 시간: 오늘 새벽 2시부터 4시까지
            - 중단 사유: DB 인덱스 재구성 작업
            - 문의처: <PHONE_1>
            - 말투: 정중하게 작성
            - 안내 목표: 고객센터 문의 폭주 방지
            - 답변 범위: 불필요한 서론 없이 핵심 결론만 간결하게 제시""",
            quote.structuredOptimizedPrompt().split("\n\n### 3\\. 출력 형식", 2)[0]);
        assertFalse(quote.structuredOptimizedPrompt().contains("1588-0000"));
        assertFalse(quote.structuredOptimizedPrompt().contains("- 배경:"));
        assertEquals(1, quote.structuredOptimizedPrompt().split("<PHONE_1>", -1).length - 1);
    }

    @Test
    void returnsBaselineAndBothOptimizationCostsInTheAnalysisResponse() {
        String prompt = "신규 고객 온보딩 회의 결과를 요약해줘. 다음 주 QA 일정과 담당자 인수인계 내용을 포함해줘. "
            + "요약은 3개 항목 이내로 정리해줘.";
        var response = client((user, input) -> Mono.empty())
            .post().uri("/v1/chat/analyze").header("X-User-Id", USER.toString())
            .contentType(MediaType.APPLICATION_JSON)
            .bodyValue(Map.of("prompt", prompt, "model", "gpt-4o", "max_tokens", 800))
            .exchange().expectStatus().isOk().expectBody(PromptQuote.class).returnResult().getResponseBody();
        var quote = stored.get();
        assertNotNull(response);
        assertEquals(quote, response);
        int originalInput = quote.estimate().originalInputTokens();
        int optimizedInput = quote.estimate().optimizedInputTokens();
        int optimizedMax = quote.optimizedMaxTokens();
        assertEquals(256, optimizedMax);
        assertTrue(optimizedInput > originalInput);
        long baseline = originalInput * 2500L + 800 * 10000L;
        var comparison = response.costComparison();
        var original = comparison.baselineOriginal();
        assertEquals("gpt-4o", original.model());
        assertEquals(originalInput, original.inputTokens());
        assertEquals(800, original.outputTokens());
        assertEquals(originalInput * 2500L, original.inputEstimatedCredits());
        assertEquals(8_000_000L, original.outputEstimatedCredits());
        assertEquals(baseline, original.totalEstimatedCredits());
        assertEquals(0, BigDecimal.valueOf(baseline, 9).compareTo(original.totalEstimatedCostUSD()));

        long modelAndPrompt = optimizedInput * 150L + optimizedMax * 600L;
        long promptOnly = optimizedInput * 2500L + optimizedMax * 10000L;
        var expectations = List.of(
                new ExpectedOption("OPT_1_MODEL_AND_PROMPT", "gpt-4o-mini", 150, 600, modelAndPrompt),
                new ExpectedOption("OPT_2_PROMPT_ONLY", "gpt-4o", 2500, 10000, promptOnly));
        assertEquals(2, comparison.options().size());
        for (var expected : expectations) {
            var option = comparison.options().stream().filter(value -> value.optionId().name().equals(expected.id()))
                .findFirst().orElseThrow();
            long saved = baseline - expected.total();
            assertEquals(expected.model(), option.estimate().model());
            assertEquals(optimizedInput * (long) expected.inputUnit(), option.estimate().inputEstimatedCredits());
            assertEquals(optimizedMax * (long) expected.outputUnit(), option.estimate().outputEstimatedCredits());
            assertEquals(expected.total(), option.estimate().totalEstimatedCredits());
            assertEquals(0, BigDecimal.valueOf(expected.total(), 9).compareTo(option.estimate().totalEstimatedCostUSD()));
            assertEquals(saved, option.savedCredits());
            assertEquals(String.format(Locale.ROOT, "%.1f%%", saved * 100.0 / baseline), option.savingRate());
        }
        String tokenBreakdown = "출력 제한으로 상한 68.0% 축소 (입력 +" + (optimizedInput - originalInput) + ", 출력 -544 토큰) · ";
        assertEquals(tokenBreakdown
                + String.format(Locale.ROOT, "모델 변경 gpt-4o → gpt-4o-mini (동일 토큰 기준 비용 %+,d 크레딧)", modelAndPrompt - promptOnly),
            comparison.options().getFirst().savingBreakdown());
        assertEquals(tokenBreakdown + "모델 유지 (gpt-4o)", comparison.options().getLast().savingBreakdown());
    }

    private record ExpectedOption(String id, String model, int inputUnit, int outputUnit, long total) {}

    @Test
    void masksSensitiveDataBeforeHistoryLookupAndHidesTheInternalFingerprint() {
        String masked = "연락처 <PHONE_1>, 메일 <EMAIL_1>";
        var quote = analyze("연락처 010-0000-0000, 메일 pii-test@example.com", 1500, (user, input) -> {
            assertEquals(masked, input);
            return Mono.empty();
        });

        assertEquals(masked, quote.maskedPromptPreview());
        assertEquals(masked, quote.originalPrompt());
        assertTrue(types(quote).contains(FeedbackType.PII_MASKED_WARNING));
        assertNull(quote.originalPromptFingerprint());
        assertNotNull(stored.get().originalPromptFingerprint());
    }
    @Test
    void rejectsInvalidRequestsWithoutLookingUpHistoryOrSavingQuotes() {
        client((user, input) -> Mono.error(new AssertionError("History should not be called")))
            .post().uri("/v1/chat/analyze").header("X-User-Id", USER.toString())
            .contentType(MediaType.APPLICATION_JSON)
            .bodyValue(Map.of("prompt", " ", "max_tokens", 1500))
            .exchange().expectStatus().isBadRequest();
        assertNull(stored.get());
    }

    private PromptQuote analyze(String prompt, int maxTokens, PromptHistory history) {
        var quote = client(history).post().uri("/v1/chat/analyze").header("X-User-Id", USER.toString())
            .contentType(MediaType.APPLICATION_JSON)
            .bodyValue(Map.of("prompt", prompt, "max_tokens", maxTokens))
            .exchange().expectStatus().isOk().expectBody(PromptQuote.class).returnResult().getResponseBody();
        assertNotNull(quote);
        return quote;
    }

    private WebTestClient client(PromptHistory history) {
        var registry = new ModelPricingRegistry(new ModelPricingProperties("test-v1", List.of(
            new ModelTariff("gpt-4o", LlmProvider.OPENAI, 2500, 10000, 1250),
            new ModelTariff("gpt-4o-mini", LlmProvider.OPENAI, 150, 600, 75))));
        var preflight = new PromptPreflight(history, (user, quote) -> {
            assertEquals(USER, user);
            return Mono.fromRunnable(() -> stored.set(quote));
        }, new ModelQuotePlanner(registry));
        return WebTestClient.bindToController(new PromptAnalysisController(preflight)).build();
    }

    private static List<FeedbackType> types(PromptQuote quote) {
        return quote.feedback().stream().map(PromptQuote.Feedback::type).toList();
    }
}
