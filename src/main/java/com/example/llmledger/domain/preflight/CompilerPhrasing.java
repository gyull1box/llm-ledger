package com.example.llmledger.domain.preflight;

import java.util.regex.Pattern;

import static com.example.llmledger.domain.preflight.PreflightPolicy.rule;

/** Noun endings are applied to semantic fields, never to raw data or clarification questions. */
final class CompilerPhrasing {
    private static final Pattern SPEECH = rule("compiler.speech");
    private static final Pattern SPOKEN = Pattern.compile("([가-힣])(?:거든요?|네요|아요|어요|습니다|는데요?|잖아요?)$");
    private static final Pattern COPULA = rule("compiler.copula");
    private static final Pattern DUTY = rule("compiler.duty");
    private static final Pattern PARTICLE = Pattern.compile("[을를]$");

    private CompilerPhrasing() {}

    static boolean reducedExplanation(String before, String after) {
        if (before.equals(after)) return false;
        return SPEECH.matcher(before).find() || SPOKEN.matcher(before).find() || DUTY.matcher(before).find()
            || COPULA.matcher(before).find() || before.matches(".*(?:죠|했어|있어|없어|었어|았어)$");
    }

    static String clean(String raw) {
        String text = raw.strip();
        if (text.matches("^(?:(?:저기|아|지금|정말|진짜|너무|좀|많이)\\s*)*(?:급해요|급합니다|급하네요|다급해요|급한데요)$")) return "";
        if (rule("prompt.small-talk").matcher(text).matches() || rule("prompt.aside").matcher(text).matches()
                || rule("prompt.courtesy").matcher(text).matches()) return "";
        text = rule("prompt.leading-noise").matcher(text + " ").replaceFirst("").strip();
        text = rule("prompt.emotion").matcher(text).replaceAll("").strip();
        text = IncidentPhrasing.clean(text);
        text = rule("evidence.plea").matcher(text).replaceFirst("");
        return text.replaceFirst("^(?:아\\s*그리고|그리고|근데|그런데|아니|제발|지금은요)\\s+", "")
            .replaceAll("[ㅠㅜ]{2,}", "").replaceAll("\\s+", " ").strip();
    }

    static String task(CompilerRequest.Action action, String value, boolean supplied) {
        String subject = value.replaceAll("한테(?=\\s)", "에게")
            .replaceFirst("^(?:이거|이를|그것|위\\s*내용)(?:을|를)?\\s*(?:바탕|기반)으로\\s*", "")
            .replaceFirst("(?:까지)?\\s*한\\s*번에\\s*(?:모두|다|전부)?$", "")
            .replaceFirst("(?:\\s+|^)(?:(?:빨리|제발|좀)\\s*)+$", "")
            .replaceFirst("\\s*(?:해\\s*)?줄\\s*수\\s*있을까(?:요)?$", "").strip();
        if (supplied) subject = subject.replaceFirst("^(?:이|그|아래|위|다음|해당|첨부한?)\\s+", "");
        subject = PARTICLE.matcher(subject).replaceFirst("").strip();
        subject = subject.replaceFirst("에\\s*(?:대해서|대해|관해서|관해)$", "")
            .replaceFirst("(차이점|차이|장단점)[이가은는]?\\s*(?:뭐야|뭔가요|무엇인가요)$", "$1").strip();
        String verb = action.verb();
        if (supplied && CompilerRequest.unspecifiedFailure(subject))
            return "제공 자료에 근거한 오류 원인 분석";
        subject = subject.replaceFirst("끊길\\s*때\\s*터지는\\s*원인$", "연결 종료 시 오류 원인");
        if (supplied && verb.equals("복구") && rule("evidence.reference").matcher(value).find()
                && subject.matches("\\S+\\s*(?:좀\\s*)?보고\\s*(?:빨리)?"))
            return "제공 자료에 근거한 장애 원인 분석 및 복구 절차 제시";
        if (verb.equals("안내") && subject.contains("원인 분석 및 ")) return subject + " 제시";
        if (verb.equals("안내") && subject.matches(".*(?:원인|왜|오류|에러).*")) verb = "분석";
        if (subject.matches(".*(?:왜|어떻게|어떤).*")) subject = subject
            .replaceFirst("(?:인가요|일까요|하나요|할까요|나요|까요|이죠|이야|인지|는지)$", "")
            .replaceFirst("왜\\s+", "").replaceFirst("어떻게\\s+", "");
        if (subject.isBlank() && supplied) subject = "제공 자료";
        if (subject.endsWith(verb)) return subject;
        return (subject + " " + verb).strip();
    }

    static String fact(String value) {
        value = rule("evidence.previously").matcher(value).replaceFirst("$1 정상 동작, ");
        String phrase = value.replaceFirst("^(?:조건|배경|상황|대상|주제)\\s*[:：]\\s*", "")
            .replaceFirst("^왜\\s+(.+?)[이가]?\\s*(?:자꾸|계속|반복해서)\\s*(?:터지|발생하|나)죠$", "$1 반복 발생")
            .replaceFirst("[을를]\\s+(?:골라|선택해|정해)야\\s*(?:해요|합니다|돼요)$", " 선택")
            .replaceAll("한테(?=\\s)", "에게")
            .replaceAll("([가-힣]+)하면\\s+", "$1 시 ")
            .replaceFirst("[을를]\\s+([가-힣]+)하느라\\s+", " $1 작업으로 ")
            .replaceFirst("([가-힣]+)해\\s*(?:주세요|줘요?)$", "$1")
            .replaceFirst("(?:[을를]\\s*)?(?:빼|제외해)\\s*(?:주세요|줘요?)$", " 제외")
            .replaceFirst("(?:[을를]\\s*)?(?:넣어|포함해)\\s*(?:주세요|줘요?)$", " 포함")
            .replaceFirst("([가-힣]+)해야\\s*(?:하는데|하므로)$", "$1 필수")
            .replaceFirst("([가-힣]+[아어와])야\\s*(?:돼요?|해요?|합니다|합니다만|됩니다)$", "$1야 함")
            .strip();
        var duty = DUTY.matcher(phrase);
        if (duty.find()) phrase = duty.replaceFirst("$1 필수");
        phrase = phrase.replaceFirst("([가-힣]+)(?:합니다|했습니다|해요|해|하네요|하거든요?)$", "$1")
            .replaceFirst("(?:됐|되었)(?:어|어요|습니다|네요|거든요?)$", " 완료")
            .replaceFirst("(?:터졌|죽었|깨졌)(?:어|어요|습니다|네요|거든요?)?$", "장애 발생")
            .replaceFirst("멈췄(?:어|어요|습니다|네요|거든요?)?$", "작동 중단")
            .replaceFirst("끊겼(?:어|어요|습니다|네요|거든요?)?$", "연결 끊김")
            .replaceFirst("(있|없)(?:어|어요|습니다|네요|거든요?)$", "$1음");
        if (COPULA.matcher(phrase).find()) {
            phrase = COPULA.matcher(phrase).replaceFirst("").replaceFirst("([은는])\\s+", ": ");
        } else {
            phrase = NounPhraseNormalizer.finish(NounPhraseNormalizer.normalize(phrase));
            var predicate = SPOKEN.matcher(phrase);
            if (predicate.find()) {
                char syllable = predicate.group(1).charAt(0);
                int tail = (syllable - '가') % 28;
                String noun = switch (tail) {
                    case 0 -> Character.toString((char) (syllable + 16));
                    case 8 -> Character.toString((char) (syllable + 2));
                    default -> syllable + "음";
                };
                phrase = predicate.replaceFirst(noun);
            }
        }
        return phrase.replaceFirst("[을를]\\s+([가-힣]+(?:\\s+필수)?)$", " $1")
            .replaceFirst("(?:[이가])\\s+(장애 발생|작동 중단|연결 끊김)$", " $1")
            .replaceAll("\\s+", " ").strip();
    }

    static boolean incomplete(String field) {
        return field.isBlank() || SPEECH.matcher(field).find() || NounPhraseNormalizer.unresolved(field)
            || field.matches(".*(?:[을를]|[하되]고|라서|해야|주세요|할게요|거든요?|했어요|인데요?|라구|거야|이야|도야|해줘요?)(?:\\s*[-·,]|$)");
    }
}
