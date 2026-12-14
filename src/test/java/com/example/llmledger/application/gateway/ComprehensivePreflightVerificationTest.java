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
    void keepsDetailsOutsideTheRepeatedOperation() {
        verify("클라이언트 연결이 종료되면 15분 동안 example@example.org로 알림이 3회 중복 발송됩니다. 원인을 알려주세요.", 800, quote -> {
            assertContains(quote, "<EMAIL_1>", "15분", "3회", "알림");
            assertNoFragments(quote, "example@example.org", "잔액", "환불", "원인 원인", "고려 사항: 원인을");
        });
    }

    @Test
    void usesTheReportedOperationCountAndAlternativesForDuplicateExecution() {
        String event = "Spring Boot에서 클라이언트 연결이 종료되면 알림이 3회 중복 실행됩니다.";
        String task = "Semaphore와 Mutex를 비교하고 원인과 해결 코드를 알려주세요.";
        for (var input : List.of(event + " " + task, task + " " + event)) {
            verify(input, 800, quote -> {
                assertContains(quote, "알림", "3회", "Semaphore vs Mutex", "수정 코드 예시");
                assertNoFragments(quote, "환불", "Redis", "잔액", "AtomicBoolean", "Lua Script", "실행됩니다");
            });
        }
    }

    @Test
    void separatesAnIncidentFromTheRequestedExplanationAndExample() {
        String input = "지금 우리가 쓰고 있는 레디스에서 캐시 스탬피드 현상이 발생해서 DB 부하가 너무 심하게 올라가고 있는데, 이걸 해결하기 위해서 퍼셉추얼이나 확률적 조기 만료(PER) 알고리즘을 적용하는 방법을 알기 쉽게 설명해 주고 자바 코드로도 예시를 하나만 보여줄 수 있을까요?";
        verify(input, 800, quote -> {
            assertContains(quote, "캐시 스탬피드", "DB 부하 급증", "퍼셉추얼", "확률적 조기 만료(PER)",
                "알고리즘 적용 방법 설명", "쉬운", "Java 코드 예시 1개");
            assertNoFragments(quote, "비교 및 추천", "우리가", "있는데", "이걸", "설명해", "있을까요", "올라가고");
            String result = quote.structuredOptimizedPrompt();
            assertEquals(1, result.split("PER", -1).length - 1, result);
            assertFalse(result.lines().filter(line -> line.startsWith("- 문제 현상:")).anyMatch(line -> line.contains("방법")));
            assertTrue(promptCost(quote) < baselineCost(quote));
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "주문이 몰리면 응답 시간이 늘어나고 있는데, 큐를 적용하는 방법을 쉽게 설명해 주세요.",
        "주문이 몰리면 응답 시간이 늘어나고 있어요. 큐 적용 방법을 쉽게 설명해 줄 수 있을까요?",
        "큐를 적용하는 방법을 쉽게 설명해줘. 주문이 몰리면 응답 시간이 늘어납니다."
    })
    void separatesSymptomsAndRequestsAcrossBoundaries(String input) {
        verify(input, 800, quote -> {
            assertContains(quote, "목적: 큐 적용 방법 설명", "문제 현상: 주문이 몰리면 응답 시간 증가", "쉬운");
            assertNoFragments(quote, "비교 및 추천", "늘어", "설명해", "있을까", "고려 사항:");
        });
    }

    @Test
    void normalizesAudienceAndRequirementsBeforeDeduplication() {
        verify("주간 재고 보고서를 작성해 주세요. 대상은 지점 관리자입니다. 반품 내역은 반드시 포함해야 합니다. "
            + "반품 내역은 반드시 포함해 주세요. 물류팀에서 검토하고 있어요.", 800, quote -> {
            assertContains(quote, "대상: 지점 관리자", "물류팀", "반품 내역", "주간 재고 보고서");
            assertNoFragments(quote, "대상은", "입니다", "해야 합니다", "있어요", "주세요");
            String result = quote.structuredOptimizedPrompt();
            assertEquals(1, result.split("반품 내역", -1).length - 1, result);
        });
    }

    @Test
    void preservesIndependentRestrictionsAndNegativeInstructions() {
        verify("물류센터에 반품이 쌓여서 출고가 늦어지고 있어요. 이번 주 안에 해결할 수 있는 방법을 알려주세요. "
            + "추가 인력은 배정할 수 없어요. 기존 계약은 변경하면 안 됩니다.", 800, quote -> {
            assertContains(quote, "출고 지연", "이번 주", "추가 인력은 배정 불가", "기존 계약은 변경 금지");
            assertNoFragments(quote, "늦어지고", "있어요", "안 됩니다", "알려주세요");
        });
    }

    @Test
    void keepsTheContentButNotTheSentenceAcrossDifferentSlotLabels() {
        for (String noun : List.of("비상구 위치", "납부 기한", "운영 시간")) {
            String instruction = noun + " 항목은 반드시 넣어 주세요.";
            verify("방문객 안내문을 작성해 주세요. " + instruction + " 사진은 빼주세요.", 800, quote -> {
                assertContains(quote, noun, "반드시 포함", "사진은 제외");
                assertNoFragments(quote, "넣어", "빼주", "주세요", "습니다");
            });
        }
    }

    @Test
    void requestsClarificationInsteadOfQuotingUnparsedConversationInASlot() {
        verify("분기 보고서를 작성해 주세요. 자료는 그때 봤던 걸로 하면 되잖아요.", 800, quote -> {
            assertFeedback(quote, FeedbackType.BROAD_REQUEST, FeedbackType.GUIDE_EXAMPLE);
            assertNoFragments(quote, "###", "고려 사항:");
            assertEquals(baselineCost(quote), promptCost(quote));
        });
    }

    @Test
    void separatesDecisionContextFromEvaluationCriteriaInEitherOrder() {
        String decision = "상품 이미지를 변환할 때 Cloud Run이랑 사내 작업 큐 방식 중에서 어떤 게 나을지 고민입니다.";
        String criteria = "처리 단가랑 운영 난이도를 기준으로 장단점을 비교해서 표로 정리해 주세요.";
        for (String input : List.of(decision + " " + criteria, criteria + " " + decision)) {
            verify(input, 800, quote -> {
                assertContains(quote, "목적: 상품 이미지 변환 방식 비교 및 추천",
                    "비교 검토 대상: Cloud Run vs 사내 작업 큐", "비교 기준: 처리 단가, 운영 난이도", "형식: 표");
                assertNoFragments(quote, "문제 현상:", "고려 사항:", "고민", "비교해서", "어떤 게");
            });
        }
    }

    @Test
    void keepsUnrelatedRequirementsAndKoreanAlternatives() {
        verify("예산과 소요 시간이 비교 기준입니다. 재고 실사에 전수 조사와 표본 조사 중 어느 쪽이 적합할까요? "
            + "검사 기간은 5일 이내로 제한해 주세요.", 800, quote -> {
            assertContains(quote, "재고 실사 방식 비교 및 추천", "전수 조사 vs 표본 조사", "비교 기준: 예산, 소요 시간", "5일 이내");
            assertNoFragments(quote, "문제 현상:", "어느 쪽", "비교 기준입니다");
        });
    }

    @Test
    void comparesTwoActionsWithoutRepeatingTheRequest() {
        verify("서류를 우편으로 보낼지 직접 전달할지 결정해야 합니다. 배송비와 소요 시간을 기준으로 두 방안을 비교해 주세요.",
            800, quote -> {
                assertContains(quote, "서류", "우편으로 보내기 vs 직접 전달하기", "비교 기준: 배송비, 소요 시간");
                assertNoFragments(quote, "비교 비교", "결정해야 합니다", "고려 사항:");
            });
    }

    @Test
    void keepsTheSummaryObjectOnlyOnce() {
        verify("다음 달 공연 일정을 정리해 주세요. 취소 건은 반드시 제외해 주세요.", 800, quote -> {
            assertContains(quote, "목적: 다음 달 공연 일정 핵심 요약", "취소 건");
            assertEquals(1, quote.structuredOptimizedPrompt().split("공연 일정", -1).length - 1);
        });
    }

    @Test
    void separatesAlternativesAndCriteriaInOneClause() {
        verify("방문 접수와 온라인 예약의 장단점을 대기 시간과 취소율 기준으로 표로 비교해 주세요.", 800, quote -> {
            assertContains(quote, "비교 검토 대상: 방문 접수 vs 온라인 예약", "비교 기준: 대기 시간, 취소율", "형식: 표");
            assertNoFragments(quote, "비교 비교", "문제 현상:", "고려 사항:");
        });
    }

    @Test
    void separatesErrorEvidenceFromRequestedSteps() {
        verify("검색하면 간헐적으로 504 오류가 발생합니다. 원인과 점검 절차를 알려주세요.", 800, quote -> {
            assertContains(quote, "목적: 504 오류 원인 분석", "문제 현상: 검색하면", "점검 절차");
            assertNoFragments(quote, "절차를 원인", "고려 사항: 원인");
        });
    }

    @Test
    void keepsActualIncidentsSeparateFromChoices() {
        verify("알림 발송 시 문자와 이메일 중 어떤 게 적합할까요? 대량 발송하면 전송이 실패합니다. "
            + "도달률과 단가 관점에서 장단점을 비교해 주세요.", 800, quote -> {
            assertContains(quote, "문자 vs 이메일", "문제 현상: 대량 발송하면 전송이 실패", "비교 기준: 도달률, 단가");
            assertNoFragments(quote, "문제 현상: 알림", "고려 사항: 도달률", "3개 안");
        });
    }

    @Test
    void preservesRetentionDurationWithoutRepeatingTheDeliverable() {
        verify("다음 주부터 출입 기록을 30일간 보관해야 합니다. 보안팀이 사용할 인수인계 문서를 작성해 주세요. "
            + "승인 절차는 반드시 포함해 주세요.", 800, quote -> {
            assertContains(quote, "목적: 보안팀이 사용할 인수인계 문서 초안 작성", "다음 주부터 출입 기록 30일간 보관", "승인 절차");
            assertEquals(1, quote.structuredOptimizedPrompt().split("인수인계 문서", -1).length - 1);
            assertNoFragments(quote, "문서를 초안", "보관해야 합니다");
        });
    }

    @Test
    void separatesMaskedRedisSettingsFromPoolExamples() {
        String input = "Redis 연결이 간헐적으로 끊깁니다. 설정 파일 점검 요청.\n"
            + "spring.data.redis.host=192.0.2.20\nspring.data.redis.password=synthetic_only!\n"
            + "user_email=example_user@example.org\ntimeout: 0 ...";
        verify(input, 800, quote -> {
            assertFeedback(quote, FeedbackType.PII_MASKED_WARNING);
            assertContains(quote, "Redis 커넥션", "<HOST_1>", "<PASSWORD_1>", "<EMAIL_1>",
                "설정 요약", "timeout: 0", "예시", "lettuce.pool.max-active: 8", "max-idle: 8", "min-idle: 0",
                "커넥션 누수", "타임아웃", "운영 권장 설정값");
            assertNoFragments(quote, "고려 사항", "초안 작성", "user_<", "synthetic_only", "192.0.2.20", "@example.org");
            assertTrue(quote.originalPrompt().contains("user_email=<EMAIL_1>"));
            assertFalse(quote.originalPrompt().contains("synthetic_only"));
        });
        verify(input.replace("0 ...", "2500ms\nspring.data.redis.lettuce.pool.max-active=21\nmax-idle: 5\nmin-idle: 2"), 800, quote -> {
            assertContains(quote, "timeout: 2500ms", "max-active: 21", "max-idle: 5", "min-idle: 2");
            assertNoFragments(quote, "max-active: 8", "예시", "고려 사항");
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"", ", ... (중략 45줄) ..."})
    void projectsOnlyTheAmountsOfACompleteOrder(String omission) {
        String input = "주문 API 응답의 금액 정합성을 검증해 주세요.\n`"
            + """
            {"status":200,"data":{"orderId":300,"items":[{"id":1,"price":1200,"qty":3},{"price":700,"qty":2}],"discount":500,"totalAmount":4800%s}}
            """.formatted(omission).strip() + "`";
        verify(input, 800, quote -> {
            assertContains(quote, "검증 규칙", "price * qty", "discount", "입력 데이터", "1줄", "2가지",
                "{\"items\":[{\"price\":1200,\"qty\":3},{\"price\":700,\"qty\":2}],\"discount\":500,\"totalAmount\":4800}");
            assertNoFragments(quote, "중략", "orderId", "status", "고려 사항");
        });
    }

    @Test
    void preservesIncompleteOrderDataAndFencedJson() {
        var incomplete = "주문 금액 정합성 검증\n{\"items\":[{\"price\":30}],\"discount\":2,\"totalAmount\":28}";
        verify(incomplete, 800, quote -> assertEquals(incomplete, quote.structuredOptimizedPrompt()));
        String code = "```json\n{\"items\":[{\"price\":30,\"qty\":2}],\"discount\":2,\"totalAmount\":58}\n```";
        verify("주문 금액 정합성 검증\n" + code, 800, quote -> assertContains(quote, code));
    }

    @Test
    void nominalizesScheduledOperationalRisksAndPreservesTheChecklist() {
        String input = "안녕하세요! 다음 주 금요일에 사내 주문 시스템 오픈하는데 장애 나면 큰일이라서요. "
            + "운영팀이랑 개발팀 같이 볼 점검 항목 리스트로 정리해 줄 수 있을까요? 너무 길지 않게 부탁드려요. 감사합니다!";
        verify(input, 800, quote -> {
            assertContains(quote, "고려 사항: 다음 주 금요일 사내 주문 시스템 오픈 시 장애 발생 상황",
                "운영팀", "개발팀", "핵심 항목 10개 이내", "형식: 리스트");
            assertNoFragments(quote, "큰일", "하는데", "같이 볼", "이랑", "부탁드려요", "감사합니다");
        });
        verify("내일 오전 9시에 정산 배포할 예정인데 오류가 생기면 걱정이에요. 점검 순서를 정리해주세요.", 800,
            quote -> assertContains(quote, "내일 오전 9시 정산 배포 시 오류 발생 상황"));
    }

    @Test
    void deduplicatesConditionsWithoutLosingSeparateFailureModes() {
        String input = "결제하면 요청이 실패합니다. 결제하면 요청이 실패합니다! 환불하면 전송이 실패합니다. "
            + "처리 리전은 서울. 처리 리전은 서울! 재현 환경은 테스트 서버. 오류 원인을 알려주세요.";
        verify(input, 800, quote -> {
            String result = quote.structuredOptimizedPrompt();
            for (String fragment : List.of("- 문제 현상:", "- 고려 사항:", "결제하면 요청이 실패", "환불하면 전송이 실패",
                    "처리 리전은 서울", "재현 환경은 테스트 서버")) {
                assertEquals(1, result.split(java.util.regex.Pattern.quote(fragment), -1).length - 1, result);
            }
        });
    }

    @Test
    void separatesMisreportedCostFromTheRequestedBehavior() {
        String input = "그리고.. 모호한 요청에서 예상 비용이 늘었는데 절감이라고 표시되는 문제가 있어. "
            + "추가 정보가 필요한 경우는 환경, 요청, 최근 변경점 등등.. 필요한 값을 응답에 표시하고 최적화하지 않아야 함";
        verify(input, 800, quote -> {
            assertContains(quote, "비용", "절감", "환경, 요청, 최근 변경점", "최적화 보류");
            assertEquals(1, quote.structuredOptimizedPrompt().split("- 문제 현상:", -1).length - 1);
            assertNoFragments(quote, "그리고..", "고려 사항:", "초안 작성", "등등", "문제가 있어");
        });
    }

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
