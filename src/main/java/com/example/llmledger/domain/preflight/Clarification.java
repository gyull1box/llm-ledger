package com.example.llmledger.domain.preflight;

import com.example.llmledger.domain.preflight.PromptQuote.Feedback;
import com.example.llmledger.domain.preflight.PromptQuote.Quality;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/** Decide whether the request has enough information before generating a candidate or reducing its budget. */
public final class Clarification {
    private static final Pattern FILLER = Pattern.compile(
        "^(?:(?:이거|이것|그거|그것|위 내용|이 내용|아래 내용|이 문제)[을를]?\\s*|"
            + "(?:좀|제발|다시|그냥|빨리|알아서|대충|자세히|간단하게|적당히|아무리 해도|계속|자꾸)\\s*)++");
    private static final Pattern ACTION = Pattern.compile(
        "(?:(?:정리|요약|번역|설명|작성|분석|확인|검토|해결|수정|추천|개선|처리|최적화)(?:좀)?해|도와|고쳐|봐|찾아|만들어|해)"
            + "(?:줘요?|주세요|주실래요|주실수있나요)|어떻게(?:해야하나요|하죠|해야해요)|알려줘요?");
    private static final Pattern FAILURE = Pattern.compile(
        "(?:왜)?안(?:돼요?|됩니다|되네요|되나요|되는지|되죠|되잖아요)(?:찾아줘요?|알려줘요?)?"
            + "|(?:오류|에러|문제|버그)(?:가)?(?:나요|발생|발생해요|발생했습니다|생겼어요|원인(?:알려줘요?)?|해결해줘)?"
            + "|(?:이전안내적용후에도)?동일증상지속|(?:실행가능한)?코드로재작성|불필요한설명제외");
    private static final Pattern NEEDS_SOURCE = Pattern.compile("정리|요약|번역|설명\\s*(?:좀\\s*)?해");
    private static final String ARTIFACT =
        "(?:기능|코드|함수|메서드|클래스|모듈|스크립트|API|엔드포인트|화면|웹사이트|프로그램|앱|봇|서버)";
    private static final Pattern IMPLEMENTATION = Pattern.compile(
        "(?:(?:구현|개발|코딩|프로그래밍)|" + ARTIFACT
            + "(?:[을를도만]|으로|로)?\\s*(?:(?:좀|다시|새로|간단히|간단하게|잘|직접|하나만?)\\s*)*+"
            + "(?:만들어|짜|작성|추가|생성|구축|제작|써|부탁))"
            + "(?:해|을|를)?\\s*(?:줘요?|주세요|주실래요|(?:줄|주실)\\s*수\\s*있(?:나요|을까요?)|부탁(?:해요?|드립니다|드려요)?|요청(?:합니다)?)?"
            + "[.!?。！？]*$", Pattern.CASE_INSENSITIVE);
    // A framework or feature name alone doesn't specify what the implementation must do.
    private static final Pattern BEHAVIOR = Pattern.compile(
        "(?:[가-힣]는|[가-힣]할)(?<!사용할)(?<!작동하는)(?<!돌아가는)\\s+" + ARTIFACT
            + "|받아|반환|응답(?:해|하|으로)|출력(?:해|하)|저장(?:해|하)|발급(?:해|하)"
            + "|(?:와|과|랑)\\s+\\S+\\s+(?:간\\s+)?(?:연동|통합|동기화|이용한|사용한)"
            + "|[을를]\\s*(?:이용한|사용한|이용해|사용해|활용해)"
            + "|(?:성공|실패|오류|초과|만료|등록|요청|클릭)\\s*시\\s+\\S|(?:하면|되면|할\\s*때)\\s+\\S"
            + "|(?:범위|입출력|입력값|출력값|예외 처리|요구사항)\\s*[:：]\\s*\\S"
            + "|(?:GET|POST|PUT|DELETE|PATCH)\\s+/\\S|\\d+\\s*(?:회|초|분|시간|일|건|개)\\s*(?:이내|이상|까지|마다)"
            + "|(?:화면|API|서버|프론트엔드|백엔드|테스트)만\\s*(?:구현|작성|개발|필요)", Pattern.CASE_INSENSITIVE);

    private Clarification() {}

    private static final Pattern GUIDE_FIELD = Pattern.compile("^(?:배경|환경|범위|입출력|예외 처리)\\s*[:：]");

    static boolean isGuideField(String clause) {
        return GUIDE_FIELD.matcher(clause).find();
    }

    static boolean requestsImplementation(PromptRules.Prepared prepared) {
        return prepared.sentences().stream().anyMatch(sentence -> IMPLEMENTATION.matcher(sentence).find());
    }

    static Optional<PromptRules.Result> assess(PromptRules.Classified classified, int maxTokens) {
        var prepared = classified.prepared();
        if (prepared.input().code().hasCode() || prepared.log().present()) {
            return Optional.empty();
        }
        boolean unspecified = prepared.sentences().stream().allMatch(sentence -> {
            String clause = FILLER.matcher(sentence).replaceFirst("").replaceAll("[\\s.!?。！？;,]", "");
            return clause.isEmpty() || ACTION.matcher(clause).matches() || FAILURE.matcher(clause).matches();
        });
        if (unspecified) {
            return Optional.of(request(prepared, maxTokens, "요청을 구체화할 정보가 부족해 최적화를 보류했습니다. 원문과 출력 상한을 유지합니다."));
        }
        if (classified.implementation() && !classified.architecture() && !BEHAVIOR.matcher(prepared.prose()).find()) {
            return Optional.of(implementation(prepared, maxTokens));
        }
        return Optional.empty();
    }

    private static PromptRules.Result implementation(PromptRules.Prepared prepared, int maxTokens) {
        return new PromptRules.Result(prepared.input().protectedText(), maxTokens, new Quality(75, 75), List.of(
            new Feedback(FeedbackType.BROAD_REQUEST, "구현 범위가 너무 넓어 최적화를 보류했습니다. 예상 크레딧은 그대로입니다."),
            new Feedback(FeedbackType.MISSING_CONSTRAINTS,
                "누가 어떤 상황에서 사용할 기능인지 배경을 적어 주세요. 사용 환경과 구현 범위, 입력에 따른 동작이나 예외 처리 조건을 추가해 주세요."),
            new Feedback(FeedbackType.GUIDE_EXAMPLE, "배경: 사내 관리 화면에서 운영 담당자가 사용할 기능입니다."),
            new Feedback(FeedbackType.GUIDE_EXAMPLE, "환경: Java 25와 Spring Boot를 사용합니다."),
            new Feedback(FeedbackType.GUIDE_EXAMPLE, "범위: 화면은 이미 있으니 서버 API와 단위 테스트만 구현해 주세요."),
            new Feedback(FeedbackType.GUIDE_EXAMPLE, "입출력: 요청을 JSON으로 받고 성공하면 처리 결과와 식별자를 반환해 주세요."),
            new Feedback(FeedbackType.GUIDE_EXAMPLE, "예외 처리: 필수 입력값이 빠지면 해당 항목과 오류 메시지를 반환해 주세요.")));
    }

    public static List<Feedback> generalGuides() {
        return List.of(
            new Feedback(FeedbackType.GUIDE_EXAMPLE, "범위: 첨부한 자료에서 결제 실패와 관련된 부분만 다뤄 주세요."),
            new Feedback(FeedbackType.GUIDE_EXAMPLE, "조건: 확인되지 않은 내용은 추측하지 말고 별도로 표시해 주세요."),
            new Feedback(FeedbackType.GUIDE_EXAMPLE, "대상: 프로젝트를 처음 접하는 팀원이 이해할 수 있게 작성해 주세요."),
            new Feedback(FeedbackType.GUIDE_EXAMPLE, "요청: 핵심 내용과 다음 조치를 표로 정리해 주세요."));
    }

    static PromptRules.Result unparsed(PromptRules.Prepared prepared, int maxTokens) {
        return request(prepared, maxTokens, "상황과 요청을 구분하기 어려워 최적화를 보류했습니다. 현상, 조건, 원하는 결과를 한 줄씩 나눠 주세요.");
    }

    private static PromptRules.Result request(PromptRules.Prepared prepared, int maxTokens, String reason) {
        var feedback = new ArrayList<Feedback>();
        feedback.add(new Feedback(FeedbackType.BROAD_REQUEST, reason));
        boolean document = NEEDS_SOURCE.matcher(prepared.prose()).find();
        feedback.add(new Feedback(FeedbackType.MISSING_CONSTRAINTS, document
            ? "원문이나 주제를 추가하고 범위, 조건, 대상 독자와 원하는 결과를 알려 주세요."
            : "사용 환경, 실행한 요청이나 코드, 기대한 결과와 실제 결과, 최근 변경점을 알려 주세요. 로그에서 개인정보와 인증 정보는 지워 주세요."));
        if (!document) {
            feedback.add(new Feedback(FeedbackType.GUIDE_EXAMPLE, "환경: Java 25와 Spring WebFlux를 사용합니다."));
            feedback.add(new Feedback(FeedbackType.GUIDE_EXAMPLE, "최근 변경점: 배포 직전에 요청 본문의 형식을 변경했습니다."));
        }
        feedback.addAll(generalGuides());
        return new PromptRules.Result(prepared.input().protectedText(), maxTokens, new Quality(75, 75), feedback);
    }
}
