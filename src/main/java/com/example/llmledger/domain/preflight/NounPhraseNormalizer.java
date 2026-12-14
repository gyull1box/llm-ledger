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

    private NounPhraseNormalizer() {}

    static String normalize(String clause) {
        String text = END.matcher(clause.strip()).replaceFirst("");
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

    private static String object(String subject) {
        return subject.strip().replaceFirst("[을를]$", "");
    }
}
