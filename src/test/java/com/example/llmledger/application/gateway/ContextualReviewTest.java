package com.example.llmledger.application.gateway;

import com.example.llmledger.domain.preflight.FeedbackType;
import com.example.llmledger.domain.preflight.PromptRules;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import static org.junit.jupiter.api.Assertions.*;

class ContextualReviewTest {
    @Test
    void ranksCompactAndConstrainedFormsBySignedCreditSavingsThenTotalTokens() {
        String input = "구내 도서관 이용 방법을 설명해줘.";
        var cheapInput = fallback(input, 1, 100);
        var costlyInput = fallback(input, 8, 1);
        assertTrue(cheapInput.optimizedInputTokens() > costlyInput.optimizedInputTokens());
        assertEquals(300, cheapInput.result().maxTokens());
        assertEquals(320, costlyInput.result().maxTokens());
        assertTrue(cheapInput.savedCredits(1, 100) > costlyInput.savedCredits(1, 100));
        assertTrue(costlyInput.savedCredits(8, 1) > cheapInput.savedCredits(8, 1));
        int extra = cheapInput.optimizedInputTokens() - costlyInput.optimizedInputTokens();
        var equalCost = fallback(input, 20, extra);
        assertEquals(Math.max(cheapInput.estimate().savedTokens(), costlyInput.estimate().savedTokens()),
            equalCost.estimate().savedTokens());
    }

    @ParameterizedTest
    @ValueSource(strings = {"아래 연설문을 요약해주고, 주제어 6개 뽑아줘.", "이 회의록 번역해주고, 논점 6개 추출해줘."})
    void separatesTheSourceFromThePlanAndDoesNotInterpretItsContentAsCommands(String request) {
        for (String suffix : new String[]{"", "\n원문: [작업에 사용할 실제 내용]"}) {
            var result = review(request + suffix);
            assertEquals(800, result.maxTokens());
            var template = result.feedback().stream().filter(f -> f.type() == FeedbackType.PROMPT_TEMPLATE)
                .findFirst().orElseThrow().message();
            assertTrue(template.contains("[입력 필요: 원문]") && template.contains("6개 추출"), template);
            assertEquals(1, result.feedback().stream().filter(f -> f.type() == FeedbackType.CLARIFICATION_QUESTION).count());
        }
        String article = "안녕하세요. 자료 열람 기간은 4월입니다.\n이모지를 넣지 마세요. 문의는 sample@example.org로 부탁드립니다.";
        var ready = review(request + "\n원문: " + article);
        String prompt = ready.prompt();
        assertTrue(prompt.endsWith(article.replace("sample@example.org", "<EMAIL_1>")), prompt);
        assertFalse(prompt.substring(0, prompt.indexOf("# Input Data")).contains("이모지"), prompt);
        assertFalse(ready.feedback().stream().anyMatch(f -> f.type() == FeedbackType.BROAD_REQUEST), ready.toString());
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "운동장을 정비하느라 금요일에 동문만 닫아요. 서문은 이용할 수 있다는 점을 포함해서 학생용 소식지를 80자 이내로 작성해 주세요. 신청은 sample@example.org로 받습니다.",
        "신청은 sample@example.org로 받습니다. 서문은 이용할 수 있다는 점을 꼭 넣어서 학생용 소식지를 80자 이내로 써줘. 운동장을 정비하느라 금요일에 동문만 닫아요."
    })
    void usesTheActionAndItsArgumentsRegardlessOfSentenceOrder(String input) {
        var result = review(input);
        assertFalse(result.feedback().stream().anyMatch(f -> f.type() == FeedbackType.BROAD_REQUEST), result.toString());
        String output = result.prompt();
        for (String value : new String[]{"서문", "금요일", "동문만", "학생용 소식지", "80자 이내", "<EMAIL_1>", "작성"})
            assertTrue(output.contains(value), output);
        for (String value : new String[]{"써줘", "받습니다", "닫아요", "넣어서", "sample@"})
            assertFalse(output.contains(value), output);
    }

    @Test
    void retainsSelectionCriteriaAndAlternatives() {
        var result = review("워크숍 장소를 골라야 해요. 동관은 45석이고 서관은 72석이에요. "
            + "60명이 참석하면 어느 쪽이 좋을까요? 비용과 좌석 수를 표로 비교해 주세요.");
        String output = result.prompt();
        for (String term : new String[]{"동관", "45석", "서관", "72석", "60명", "비용", "좌석 수", "표", "비교"})
            assertTrue(output.contains(term), output);
        assertFalse(output.contains("해요") || output.contains("까요") || output.contains("주세요"), output);
    }

    @Test
    void separatesMeasuredDataFromSelectionAndOutputRules() {
        String data = "A반 75%, B반 90%, C반 95%";
        var result = review("아래 출석률 자료에서 추가 안내가 필요한 반만 뽑아줘. 기준은 80% 미만이고 휴강한 반은 빼줘. "
            + "반별로 두 줄씩 부탁해요.\n" + data);
        String output = result.prompt();
        for (String term : new String[]{"출석률", "추출", "80% 미만", "휴강한 반 제외", "두 줄씩", data})
            assertTrue(output.contains(term), output);
        assertFalse(output.contains("뽑아줘") || output.contains("부탁해요"), output);
        assertEquals(output.indexOf(data), output.lastIndexOf(data));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "지난주까지 잘 동작하던 수거 신청 화면이 오늘 오전에 멈췄어요. 관리팀에 보고해야 합니다. 아래 기록을 보고 원인을 찾아주세요.",
        "아 진짜 미치겠네요. 지난주까지만 해도 잘 돌아가던 수거 신청 화면이 오늘 오전에 갑자기 터졌어요. 관리팀한테 보고해야 하는데 큰일 났습니다. 이 기록 좀 보고 빨리 살려주세요!"
    })
    void retainsTheKnownProblemAndAsksOnlyForTheReferencedEvidence(String input) {
        var pending = review(input);
        var notes = pending.feedback();
        var template = notes.stream().filter(f -> f.type() == FeedbackType.PROMPT_TEMPLATE).findFirst().orElseThrow().message();
        for (String term : new String[]{"수거 신청 화면", "지난주", "오늘 오전", "관리팀", "원인", "[입력 필요:", "기록"})
            assertTrue(template.contains(term), template);
        for (String term : new String[]{"미치겠", "큰일", "살려", "해주세요", "터졌", "오타", "초안 작성"})
            assertFalse(template.contains(term), template);
        assertEquals(1, notes.stream().filter(f -> f.type() == FeedbackType.CLARIFICATION_QUESTION).count());
        assertEquals(800, pending.maxTokens());
        String guide = notes.stream().filter(f -> f.type() == FeedbackType.GUIDE_EXAMPLE).findFirst().orElseThrow().message();
        deferred(input + "\n" + guide);
        var ready = review(input + "\n기록: ERROR 503 sample@example.org");
        assertFalse(ready.feedback().stream().anyMatch(f -> f.type() == FeedbackType.BROAD_REQUEST), ready.toString());
        assertTrue(ready.prompt().contains("ERROR 503 <EMAIL_1>") && ready.prompt().contains("관리팀"), ready.prompt());
        assertFalse(ready.prompt().contains("입력 필요") || ready.prompt().contains("sample@"), ready.prompt());
    }

    @Test
    void distinguishesReferenceFromAnActualTrace() {
        String task = "영상 변환기가 어제부터 실패합니다. 다음 로그를 분석해 주세요.";
        var pending = review(task);
        assertTrue(pending.feedback().stream().anyMatch(f -> f.type() == FeedbackType.PROMPT_TEMPLATE), pending.toString());
        var completed = review(task + "\nERROR transcoder failed at step 3");
        assertTrue(completed.prompt().contains("영상 변환기") && completed.prompt().contains("step 3"), completed.prompt());
        assertFalse(completed.feedback().stream().anyMatch(f -> f.type() == FeedbackType.BROAD_REQUEST));
        assertFalse(review("서비스 로그 보관 정책을 3줄로 요약해줘.").feedback().stream()
            .anyMatch(f -> f.type() == FeedbackType.PROMPT_TEMPLATE));
    }
    @Test
    void refusesConflictingInstructionsEvenWhenTheSubjectIsClear() {
        String input = "입장 절차를 설명해줘. 이모지 사용 금지. 이모지는 꼭 넣어주세요.";
        deferred(input);
        assertFalse(review(input).feedback().stream().anyMatch(f -> f.type() == FeedbackType.PROMPT_TEMPLATE));
    }

    @Test
    void keepsIndependentStyleChoicesWhenTheTopicArrivesLater() {
        String preferences = "이모티콘은 쓰지 마세요. 관료적인 어투는 피하고, 문장당 28자를 넘기지 말고, "
            + "전문용어는 사용하지 말고, 도입부와 결론으로 나누지 말아 주세요.";
        var pending = review(preferences);
        deferred(preferences);
        var converted = pending.feedback().stream().filter(f -> f.type() == FeedbackType.STYLE_CONSTRAINT)
            .map(f -> f.message()).toList();
        assertEquals(5, converted.size(), pending.toString());
        String output = review(preferences + "\n요청: 구내식당 다회용기 반납 절차 설명\n독자: 야간 근무자").prompt();
        for (String direction : converted) assertTrue(output.contains(direction), output);
        for (String term : new String[]{"야간 근무자", "반납 절차 설명", "28자", "일상", "친근", "단일 문단", "텍스트"})
            assertTrue(output.contains(term), output);
        assertFalse(output.contains("40자") || output.contains("말고"), output);
    }

    @Test
    void doesNotTreatAnEmptyGuideOrAnAudienceAsTheTask() {
        String base = "이모지 금지. 전문 용어 쓰지 마. 이모지 금지.\n독자: 자원봉사자";
        for (String input : new String[]{base, base + "\n요청: [주제와 작업]"}) {
            deferred(input);
            var notes = review(input).feedback();
            assertEquals(2, notes.stream().filter(f -> f.type() == FeedbackType.STYLE_CONSTRAINT).count());
            assertFalse(notes.stream().anyMatch(f -> f.type() == FeedbackType.GUIDE_EXAMPLE && f.message().startsWith("독자:")));
        }
    }

    @Test
    void extractsAnEditingBriefWithoutPretendingThereIsADraft() {
        String output = review("클라우드 엔지니어 경력직으로 이직할 건데 경력기술서 좀 봐줘. "
            + "Kubernetes와 Terraform 경험 위주로 썼어. 좀 밋밋한데 성과가 돋보이게 다듬어줘. 과장은 하지 마.").prompt();
        for (var fact : new String[]{"클라우드 엔지니어", "Kubernetes", "Terraform", "경력직", "# Task", "[입력 필요:", "사실"})
            assertTrue(output.contains(fact), output);
        assertFalse(output.contains("해결 코드") || output.contains("다듬어줘") || output.contains("밋밋한데"), output);
    }

    @ParameterizedTest
    @ValueSource(strings = {"맞춤법과 빠진 항목을 점검하고 조치 방법을 적어주세요.", "오탈자 찾아줘.", "원문: [입력 필요: 검토할 원문]\n띄어쓰기를 검사해줘."})
    void requiresSourceForProofreading(String message) {
        deferred(message);
    }

    @Test
    void keepsTheSourceSeparateFromProofreadingInstructions() {
        String data = "안녕하세요! 다음 절차는 이후 공지할 예정입니다.";
        var output = review("맞춤법과 누락된 내용을 확인해 주세요.\n원문: " + data).prompt();
        assertTrue(output.contains(data) && output.contains("맞춤법") && output.contains("누락") && output.contains("# Task"), output);
        assertFalse(output.contains("주세요"), output);
    }

    @Test
    void protectsRepeatedNamesAndServerDetailsThroughStreaming() {
        var input = ChatInput.text("고객명이 연습별인 주문번호 DEMO-X-81 조회. 연습별의 DEMO-X-81 확인. "
            + "테이블: archive_demo. archive_demo에서 검색. 서버 경로 /var/log/example.log");
        reactor.test.StepVerifier.create(PiiGuardService.protect(input, true, (masked, cache) -> {
            assertFalse(cache);
            String body = masked.messages().getFirst().content();
            for (String part : new String[]{"연습별", "DEMO-X", "archive_demo", "example.log"})
                assertFalse(body.contains(part), body);
            return reactor.core.publisher.Flux.just("<ORDER_", "ID_1> <TABLE_1> <PATH_1>");
        })).expectNext("<ORDER_ID_1> <TABLE_1> <PATH_1>").verifyComplete();
    }

    @Test
    void turnsPolicyAndAlternativeIntoInstructionsWithoutWritingAReply() {
        var result = review("날씨 춥네요. 점심 뭐 드실래요? 상담 때문에 스트레스 받네요. "
            + "가상인 고객님(010-0000-0000, 주문번호 DEMO-991-3)이 수령 이틀 늦었다고 교환해 달라고 난리인데, "
            + "규정상 단순 지연은 교환 불가잖아요. 불쾌하지 않게 포인트 7천 원 지급하는 걸로 안내 문자 좀 써주세요. 변명처럼 들리지 않게 해주세요.");
        var output = result.prompt();
        for (String part : new String[]{"# Task", "안내 문자", "교환 요청", "교환 불가", "포인트", "7천 원",
                "이틀", "정중", "<NAME_1>", "<PHONE_1>", "<ORDER_ID_1>"}) assertTrue(output.contains(part), output);
        for (String part : new String[]{"춥네요", "난리", "가상인", "DEMO-", "스트레스", "주세요", "잖아요", "점심", "010-"})
            assertFalse(result.toString().contains(part), output);
        assertEquals(FeedbackType.PII_MASKED_WARNING, result.feedback().getFirst().type());
        assertEquals(output, review(output).prompt());
    }

    @Test
    void compilesFiltersWithoutInventingKeysOrExecutingTheQuery() {
        var result = review("지난주 등록한 판매자 중에 주문 두 번 이상 받은 사람들 명단을 뽑아줘. "
            + "테이블은 `sample_seller`와 `sample_orders`이고 컬럼명은 sid, buyer, subtotal이야. "
            + "시범 계정 \u0060demo@example.org\u0060은 빼고 출력해 줘. SQL 너무 복잡하게 짜지 마.");
        assertTrue(result.prompt().contains("\u0060<EMAIL_1>\u0060"), result.prompt());
        String output = result.prompt();
        for (String part : new String[]{"# Task", "지난주", "판매자", "두 번 이상", "<TABLE_1>", "<TABLE_2>",
                "<COLUMN_3>", "<EMAIL_1>", "제외", "가독성", "[입력 필요:", "SQL"}) assertTrue(output.contains(part), output);
        for (String part : new String[]{"sample_", "subtotal", "buyer", "demo@", "created_at", "user_id", "SELECT ", "뽑아줘"})
            assertFalse(result.toString().contains(part), output);
    }

    @Test
    void removesInfrastructureFromReviewIncludingFallbackAndFencedSql() {
        var result = PromptOptimization.propose("서버 경로 /srv/demo/staging/app.log, 주문번호: 12345000, 비밀번호: 'syntheticOnly!' 확인해줘.\n"
            + "\u0060\u0060\u0060sql\nSELECT account_ref FROM staging.invoices WHERE account_ref = 4;\n\u0060\u0060\u0060", 2)
            .atUniformRate().result();
        for (String secret : new String[]{"demo/staging", "12345000", "syntheticOnly", "invoices", "account_ref"})
            assertFalse(result.toString().contains(secret));
        assertTrue(result.prompt().contains("<PATH_") && result.prompt().contains("<TABLE_"), result.prompt());
    }

    @Test
    void distinguishesStyleConflictsFromHardContradictions() {
        var result = review("학생들에게 장비 파손 시 수리비 청구를 안내하는 문구를 작성해줘. 무섭게 경고하되 친근하게.");
        assertTrue(result.prompt().contains("단호") && result.prompt().contains("친근") && result.prompt().contains("수리비"), result.prompt());
        deferred("시설 이용 안내를 작성해줘. 분량은 최소 6줄. 최대 3줄.");
    }

    @Test
    void parsesRestrictionsBeforeTheTask() {
        var output = review("예산은 공개하지 말고, 실명은 쓰지 마. 입주자용 승강기 점검 시간을 공지해 주세요.").prompt();
        assertTrue(output.contains("예산") && output.contains("실명") && output.contains("점검 시간"), output);
        assertFalse(output.contains("쓰지 마") || output.contains("말고") || output.contains("주세요"), output);
    }

    @Test
    void securityPrecedesSummarizationIncludingForAmbiguousIdentifiers() {
        String credentials = "jdbc:postgresql://example.invalid/pay?password=synthetic";
        var result = review("<user_input>접속 오류를 분석해 주세요.\nDB " + credentials
            + "\n노드 10.200.50.33\n식별 코드: Demo_a846-B9\n</user_input>");
        assertEquals(FeedbackType.PII_MASKED_WARNING, result.feedback().getFirst().type());
        for (String secret : new String[]{"example.invalid", "synthetic", "10.200", "Demo_a846", "<user_input>"})
            assertFalse(result.toString().contains(secret));
        assertTrue(result.prompt().contains("[REDACTED_UNKNOWN]"), result.prompt());
    }

    @Test
    void separatesWritingFromTheTechnicalBackground() {
        String prompt = review("담당자가 반품 지연으로 문의했는데, 주문 API 호출 중 503 오류가 났어. 협력사 회신 적어줘.").prompt();
        assertTrue(prompt.contains("협력사 회신 작성") && prompt.contains("503 오류"), prompt);
        assertFalse(prompt.contains("났어") || prompt.contains("해결 코드"), prompt);
    }

    @Test
    void preservesBenefitsAudienceAndStyleWithoutTechnicalDiagnosis() {
        String prompt = review("저희가 정기 배송을 시작하는데 대상은 자취생이고 가격은 월 2만원인데 첫 주는 무료고 "
            + "수령 시간이 자유롭다는 장점이 있으니까 이를 강조해서 소개글을 작성할 건데 제목은 클릭하고 싶게 뽑아주고 본문은 너무 길지 않게...").prompt();
        for (String fragment : new String[]{"소개글 작성", "자취생", "월 2만원", "첫 주", "무료", "수령 시간", "제목:", "본문:"})
            assertTrue(prompt.contains(fragment), prompt);
        assertFalse(prompt.contains("원인 분석") || prompt.contains("10개") || prompt.contains("있으니까"), prompt);
    }

    @Test
    void listsInferredDeliverablesBeforeRequestingTheSource() {
        var result = review("이 성명서 번역해주고, 핵심 쟁점 4개 뽑아주고, 이를 바탕으로 게시글 2개랑 영문 요약까지 한 번에 다");
        var message = result.feedback().stream().filter(f -> f.type() == FeedbackType.MISSING_CONSTRAINTS).findFirst().orElseThrow().message();
        assertEquals(java.util.List.of("1) 성명서 번역", "2) 핵심 쟁점 4개 추출", "3) 게시글 2개 작성", "4) 영문 요약 작성"), message.lines().toList());
    }
    @ParameterizedTest
    @ValueSource(strings = {"내부 링크는 넣지 마. 회사명 공개 금지. 가격은 빼고.",
        "기술 용어 없이, 장황한 설명은 하지 말고, 외부 URL 제외", "아래 자료 요약해주고, 핵심 쟁점 4개 뽑아줘."})
    void restrictionsAndMissingSourcesDoNotSupplyAnObjective(String input) {
        deferred(input);
    }

    @Test
    void retainsEveryRestrictionAndDoesNotTurnItIntoAPositiveRequest() {
        String result = review("판매자용 반품 절차를 작성해 주세요. 수수료는 언급하지 말고, 외부 링크는 넣지 마세요. 실명 공개 금지.").prompt();
        assertTrue(result.contains("판매자") && result.contains("반품 절차"), result);
        for (String part : new String[]{"수수료", "외부 링크", "실명"}) {
            assertEquals(1, result.split(part, -1).length - 1, result);
            assertTrue(result.lines().anyMatch(line -> line.contains(part) && line.matches(".*(금지|제외)$")), result);
        }
    }

    @Test
    void splitsMultipleDeliverablesWithoutInventingACount() {
        String result = review("이 자료를 요약해주고, 핵심 쟁점 4개 뽑아주고, 대응 문구 2개랑 영문 답장까지 만들어줘.\n원문: 물류센터가 수요일부터 토요일까지 휴무입니다.").prompt();
        for (String part : new String[]{"핵심 쟁점 4개", "대응 문구 2개", "영문 답장", "수요일", "토요일"})
            assertEquals(1, result.split(part, -1).length - 1, result);
        assertFalse(result.contains("초안 1건") || result.contains("뽑아주고"), result);
    }

    private PromptOptimization.Candidate fallback(String input, long inputRate, long outputRate) {
        var candidates = new java.util.ArrayList<PromptOptimization.Candidate>();
        StepVerifier.create(PromptOptimization.compile(masked -> Mono.empty(), input, 640, inputRate, outputRate, false))
            .consumeNextWith(candidates::add).verifyComplete();
        return candidates.getFirst();
    }

    private PromptRules.Result review(String input) {
        return PromptOptimization.propose(input, 800).atUniformRate().result();
    }

    private void deferred(String input) {
        var result = review(input);
        assertEquals(input, result.prompt());
        assertEquals(800, result.maxTokens());
        var types = result.feedback().stream().map(item -> item.type()).toList();
        assertTrue(types.contains(FeedbackType.BROAD_REQUEST), result.toString());
        assertTrue(types.contains(FeedbackType.GUIDE_EXAMPLE));
        assertFalse(types.contains(FeedbackType.ALREADY_OPTIMIZED));
    }

    @ParameterizedTest
    @ValueSource(strings = {"만들어줘", "생성해 주세요", "작성 부탁드립니다", "제작해 줄 수 있을까요?", "만들고 싶어요", "써 줘"})
    void testsTheActionIndependentlyOfTheObject(String verb) {
        for (String noun : new String[]{"검수 흐름도", "조별 순환판", "Trellis-42", "행사 코너표"}) {
            deferred(noun + " " + verb);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"문장 안녕 ㅁㄴㅇㄹ 해죠", "그거 알아서 잘 해줘", "매출 추세를 정리헤주세여",
        "지난번 얘기한 걸로 부탁해", "현장 교대 순서와 다음 분기 안내", "ㅂㅈㄷ 123 ㅁㄴㅇ",
        "재고 이동표 만들어줘. 형식: 표", "생성해줘", "정산 설명서 써줘. 3줄 이내로 써줘.", "학생 관리 서비스 설계해줘.", "고객 자료 생성해줘",
        "할 일 목록 만들어줘. 5개 이상 2개 이하로 작성해 주세요."})
    void asksForClarificationInsteadOfEndorsingUnclearText(String input) {
        deferred(input);
    }

    @Test
    void consumesRealFactsButNotTheEmptyGuide() {
        String task = "환경: 사내 태블릿\n회전 현황판을 생성해줘.";
        var initial = review(task);
        deferred(task);
        var guides = initial.feedback().stream().filter(item -> item.type() == FeedbackType.GUIDE_EXAMPLE)
            .map(item -> item.message()).toList();
        assertFalse(guides.stream().anyMatch(item -> item.startsWith("환경:")));
        deferred(task + "\n" + String.join("\n", guides));
        for (String input : new String[]{task + "\n대상: 현장 반장\n필수 내용: 가동률과 잔여 시간",
                "필수 내용: 가동률과 잔여 시간\n대상: 현장 반장\n" + task}) {
            var output = review(input).prompt();
            for (String fact : new String[]{"회전 현황판", "사내 태블릿", "현장 반장", "가동률", "잔여 시간", "### 2."})
                assertTrue(output.contains(fact), output);
            assertFalse(output.contains("생성해줘"), output);
        }
    }

    @Test
    void documentAuditUsesProvidedToolingAndTarget() {
        String output = review("RUNBOOK.md를 로컬 실행 결과로 검증하고 갱신해 주세요. "
            + "pytest로 테스트하고 GET /inventory/changes 응답과 대조하세요. 데이터 삭제 금지.").prompt();
        for (String fact : new String[]{"RUNBOOK.md", "pytest", "GET /inventory/changes", "삭제 금지", "### 1단계"})
            assertTrue(output.contains(fact), output);
        assertFalse(output.contains("gradlew") || output.contains("/v1/chat") || output.contains("README"), output);
    }

    @ParameterizedTest
    @ValueSource(strings = {"RabbitMQ", "PostgreSQL"})
    void usesActualSettingsAndSymptoms(String component) {
        var output = review("connect_timeout=3200ms\n" + component
            + " 접속이 매번 실패합니다. 설정을 검토해 주세요.\npool.size=13").prompt();
        assertTrue(output.contains(component) && output.contains("설정 요약") && output.contains("3200ms")
            && output.contains("13") && output.contains("실패"), output);
        assertFalse(output.contains("Redis") || output.contains("lettuce") || output.contains("간헐"), output);
    }

    @Test
    void amountsFollowFieldRolesWithoutDroppingOtherCharges() {
        var output = review("청구 금액 불일치 검증 요청\n{\"lines\":[{\"unitPrice\":750,\"quantity\":4}],\"rebate\":200,\"grandTotal\":2700}").prompt();
        assertTrue(output.contains("unitPrice * quantity") && output.contains("rebate") && output.contains("grandTotal"), output);
        assertFalse(output.contains("discount") || output.contains("totalAmount"), output);
        String fees = "금액 정합성을 검증해 주세요.\n{\"items\":[{\"price\":15,\"qty\":4}],\"discount\":3,\"shipping\":9,\"totalAmount\":66}";
        var preserved = review(fees).prompt();
        assertTrue(preserved.contains("\"shipping\":9") && !preserved.contains("일치해야"), preserved);
    }

    @Test
    void assemblesNoticeAcrossIndependentClauses() {
        String output = review("사내 게시판 공지문을 친절하게 작성해 주세요. 문의처: <PHONE_2>\n"
            + "중단 사유: 전력 설비 교체\n작업 시간: 토요일 13:20~14:50\n무인 수령함 이용이 중단됩니다.").prompt();
        for (String fact : new String[]{"사내 게시판", "무인 수령함", "친절", "13:20~14:50", "전력 설비 교체", "문의처: <PHONE_2>"})
            assertTrue(output.contains(fact), output);
        assertTrue(output.contains("작업 시간:") && output.contains("말투:") && output.contains("중단 사유:"), output);
    }

    @Test
    void derivesTriggerAndExceptionFromTextRatherThanTheCodeLanguage() {
        var block = "~~~python\nqueue.pop()\n~~~".replace("~~~", "\u0060\u0060\u0060");
        String output = review("목록이 비어 있을 때 IndexError가 발생합니다. 원인을 알려주세요.\n" + block).prompt();
        assertTrue(output.contains("핵심 상황: 목록이 비어 있을 때 IndexError 발생") && output.contains(block), output);
        assertFalse(output.contains("NPE") || output.contains("클라이언트 연결"), output);
    }
}
