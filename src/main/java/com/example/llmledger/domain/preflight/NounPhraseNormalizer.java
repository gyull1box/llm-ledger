package com.example.llmledger.domain.preflight;

import java.util.regex.Pattern;

/** Apply only to natural-language requirements, before generic request endings are stripped. */
final class NounPhraseNormalizer {
    private static final Pattern END = Pattern.compile("[.,!?。！？]+$");
    private static final Pattern INSTRUCTION = Pattern.compile(
        "(?:해\\s*)?달라고\\s*(?:꼭\\s*)?(?:넣어|적어|포함해|명시해)\\s*주세요$");
    private static final Pattern CHECK = Pattern.compile(
        "(?:꼭\\s*)?(?:체크해야\\s*하고|(?:체크해|확인해|신경\\s*써|반영해)\\s*주세요)$");
    private static final Pattern RECEIPT = Pattern.compile(
        "(?:보내\\s*주셨어요|연락\\s*주셨어요|문의하셨는데|접수되었어요)$");
    private static final Pattern WRITE = Pattern.compile("(?:써|작성해)\\s*(?:주세요|줘요?)$");
    private static final Pattern POLITE = Pattern.compile(
        "(?:알려\\s*주세요|부탁(?:드려요|드립니다)|해\\s*(?:주세요|줘요?))$");
    private static final Pattern STATEMENT = Pattern.compile("(?<!필수)(?:입니다|됩니다)$");
    private static final Pattern EVENT_RISK = Pattern.compile(
        "(?<event>.+?)(?:하는데|할\\s*예정인데|할\\s*때|하는\\s*날|예정인데)\\s+"
            + "(?<risk>장애|오류|에러|지연|충돌|누락|중단|실패)(?:가|이)?\\s*"
            + "(?:나면|생기면|발생하면|발생할까\\s*봐|날까\\s*봐)\\s*"
            + "(?:큰일(?:이라서요|이에요|입니다|나요)|걱정(?:이라서요|이에요|입니다|돼요|됩니다))");
    private static final Pattern TIME_PARTICLE = Pattern.compile(
        "(요일|오늘|내일|모레|\\d{1,2}일|\\d{1,2}시|\\d{1,2}분)에(?=\\s)");
    private static final Pattern SHARED_REVIEW = Pattern.compile(
        "팀(?:이랑|하고|과)\\s*([가-힣A-Za-z0-9]+팀)(?:이)?\\s*(?:같이|함께)\\s*볼\\s+");
    private static final Pattern NOMINAL_ENDING = Pattern.compile(
        "(예정|필요|발생|실패|증가|감소|지연|중단|불가능|가능)(?:해요|합니다|이에요|이라서요|해서요|돼요|됩니다)$");
    private static final Pattern DURATION = Pattern.compile(
        "[을를]\\s+(\\d+\\s*(?:일|주|개월|년|시간)(?:간|\\s*동안)?)\\s+([가-힣]{2,8})해야\\s*(?:합니다|해요)$");

    private NounPhraseNormalizer() {}

    static String normalize(String clause) {
        String text = END.matcher(clause.strip()).replaceFirst("");
        var risk = EVENT_RISK.matcher(text);
        if (risk.matches()) {
            String event = TIME_PARTICLE.matcher(risk.group("event")).replaceAll("$1").strip();
            return event + " 시 " + risk.group("risk") + " 발생 상황";
        }
        var instruction = INSTRUCTION.matcher(text);
        if (instruction.find()) {
            String subject = text.substring(0, instruction.start()).strip()
                .replaceFirst("문의는(?=\\s)", "문의 시")
                .replaceFirst("(<PHONE_\\d+>)으?로\\s*연락$", "$1 연락")
                .replaceFirst("[을를]\\s+(제출|전송|등록)$", " $1");
            return (subject + " 안내 필수 포함").strip();
        }
        var check = CHECK.matcher(text);
        if (check.find()) {
            return (object(text.substring(0, check.start())) + " 필수 확인 및 반영").strip();
        }
        var receipt = RECEIPT.matcher(text);
        if (receipt.find()) {
            String subject = text.substring(0, receipt.start()).strip()
                .replaceFirst("^고객님이\\s+", "고객 ")
                .replaceFirst("(?<=요청)이$", "")
                .replaceAll(">\\s*이랑\\s+", "> 및 ");
            return (subject + " 접수 건 기준").strip();
        }
        var write = WRITE.matcher(text);
        if (write.find()) {
            String subject = text.substring(0, write.start()).strip()
                .replaceFirst("된다는\\s+안내(?=\\s)", " 안내")
                .replaceFirst("[을를]\\s+정중하게$", " 정중하게");
            return (object(subject) + " 작성").strip();
        }
        var polite = POLITE.matcher(text);
        if (polite.find()) {
            String subject = text.substring(0, polite.start()).strip();
            if (subject.endsWith("정중하게")) {
                return subject + " 작성";
            }
            if (polite.group().startsWith("부탁") && (subject.endsWith("을") || subject.endsWith("를"))) {
                String noun = object(subject);
                return noun.matches(".*(?:포함|반영|추가|제외|검토)") ? noun : noun + " 반영";
            }
        }
        return STATEMENT.matcher(text).replaceFirst("").strip();
    }

    static String sharedReview(String topic) {
        return SHARED_REVIEW.matcher(topic).replaceFirst("팀과 $1 공동 검토용 ");
    }

    static String consideration(String sentence, String topic) {
        String nominal = DURATION.matcher(topic).replaceFirst(" $1 $2 필수");
        nominal = NOMINAL_ENDING.matcher(nominal).replaceFirst("$1")
            .replaceFirst("[을를]\\s+([가-힣]{2,8})하고\\s*있(?:습니다|어요)$", " $1")
            .replaceFirst("([가-힣]+)할\\s*예정(?:이에요|입니다)?$", "$1 예정")
            .replaceFirst("([가-힣]+)해야\\s*(?:해요|돼요)$", "$1 필요")
            .replaceFirst("(장애|오류|에러)(?:가|이)?\\s*(?:나요|났어요|생겼어요)$", "$1 발생")
            .replaceFirst("(문제|이슈)(?:가|이)?\\s*있(?:어요|어|습니다)$", "$1 발생");
        // Keep unparsed statements intact, including punctuation significant to the source.
        return nominal.equals(END.matcher(sentence).replaceFirst("")) ? sentence : nominal;
    }

    private static String object(String subject) {
        return subject.strip().replaceFirst("[을를]$", "");
    }
}
