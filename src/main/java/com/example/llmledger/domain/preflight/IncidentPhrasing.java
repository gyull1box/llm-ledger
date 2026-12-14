package com.example.llmledger.domain.preflight;

import java.util.regex.Pattern;

/** Only strip bounded appeals. A symptom or a deadline can follow without punctuation. */
final class IncidentPhrasing {
    private static final Pattern DISTRESS = Pattern.compile(
        "^(?:(?:(?:아\\s*)?(?:진짜\\s*)?큰일\\s*났(?:어요|습니다|네요)|[ㅠㅜ]{2,})[\\s,.!?。！？;]*)+");
    private static final Pattern PLEA = Pattern.compile(
        "(?<!\\S)(?:(?:빨리|제발)\\s*(?:좀\\s*)?봐\\s*(?:주세요|줘요?)|답답하네(?:요)?|어떡하(?:죠|나요|지))"
            + "[\\s.!?。！？;ㅠㅜ]*$");
    private static final Pattern UNCERTAINTY = Pattern.compile(
        "(?<!\\S)(?:갑자기\\s*)?왜\\s*이러는지\\s*(?:모르겠어요|모르겠습니다)[.!?。！？]*$");
    private static final Pattern LAST_WORKING = Pattern.compile("까지는?\\s*잘\\s*(?:됐|되었|되)(?:는데|어요|습니다)$");
    private static final Pattern PRIOR_ATTEMPT = Pattern.compile(
        "^(?:아니\\s*)?(?:이거\\s*)?(?:아까|이전에|앞서)\\s*(?:알려준|안내한|알려주신)\\s*대로\\s*(?:했는데|해도)\\s*");
    private static final Pattern SAME_FAILURE = Pattern.compile(
        "(?:똑같이|여전히|아직도)\\s*안\\s*되(?:잖아요|네요|는데요)[;\\s.!?]*"
            + "(?:제대로\\s*된\\s*거\\s*맞아요[?？]*)?$");
    private static final Pattern NO_EXPLANATION = Pattern.compile("^(?:쓸데없는|불필요한)\\s*설명\\s*말고\\s*");
    private static final Pattern RUNNABLE = Pattern.compile("(?:진짜\\s*|실제로\\s*)?(?:돌아가는|동작하는)\\s*코드로");
    private static final Pattern REWRITE = Pattern.compile("(?<=코드로)\\s*다시\\s*(?:짜|작성해)\\s*(?:줘요?|주세요)[.!?]*$");

    private IncidentPhrasing() {}

    static String clean(String sentence) {
        String text = DISTRESS.matcher(sentence).replaceFirst("");
        text = PLEA.matcher(text).replaceFirst("").strip();
        text = UNCERTAINTY.matcher(text).replaceFirst("").strip();
        text = LAST_WORKING.matcher(text).replaceFirst("까지 정상 동작");
        if (SAME_FAILURE.matcher(text).find()) {
            text = PRIOR_ATTEMPT.matcher(text).replaceFirst("이전 안내 적용 후에도 ");
            text = SAME_FAILURE.matcher(text).replaceFirst("동일 증상 지속");
        }
        if (REWRITE.matcher(text).find()) {
            text = NO_EXPLANATION.matcher(text).replaceFirst("불필요한 설명 제외. ");
            text = RUNNABLE.matcher(text).replaceFirst("실행 가능한 코드로");
            text = REWRITE.matcher(text).replaceFirst(" 재작성");
        }
        return text;
    }
}
