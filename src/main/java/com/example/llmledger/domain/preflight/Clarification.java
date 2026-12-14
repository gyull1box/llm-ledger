package com.example.llmledger.domain.preflight;

import com.example.llmledger.domain.preflight.PromptQuote.Feedback;
import com.example.llmledger.domain.preflight.PromptQuote.Quality;
import java.util.ArrayList;
import java.util.regex.Pattern;

/** Ask for evidence only when every clause lacks a concrete subject or source material. */
final class Clarification {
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

    private Clarification() {}

    static boolean needed(PromptRules.Prepared prepared) {
        if (prepared.input().code().hasCode() || prepared.log().present()) {
            return false;
        }
        return prepared.sentences().stream().allMatch(sentence -> {
            String clause = FILLER.matcher(sentence).replaceFirst("").replaceAll("[\\s.!?。！？;,]", "");
            return clause.isEmpty() || ACTION.matcher(clause).matches() || FAILURE.matcher(clause).matches();
        });
    }

    static PromptRules.Result request(PromptRules.Prepared prepared, int maxTokens) {
        return request(prepared, maxTokens, "요청을 구체화할 정보가 부족해 최적화를 보류했습니다. 원문과 출력 상한을 유지합니다.");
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
        return new PromptRules.Result(prepared.input().protectedText(), maxTokens, new Quality(75, 75), feedback);
    }
}
