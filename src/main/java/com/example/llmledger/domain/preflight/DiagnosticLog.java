package com.example.llmledger.domain.preflight;

import java.util.List;
import java.util.regex.Pattern;

/** Keep diagnostic evidence out of sentence, intent and output-format matching. */
record DiagnosticLog(List<String> lines) {
    private static final Pattern ENTRY = Pattern.compile(
        "^\\h*(?:\\[?\\d{4}-\\d{2}-\\d{2}[T ]\\d\\d:\\d\\d:\\d\\d[.,\\dZ+:\\-]*\\]?\\h+)?"
            + "(?:TRACE|DEBUG|INFO|WARN|ERROR|FATAL)\\h+");
    private static final Pattern FRAME = Pattern.compile(
        "^\\h*(?:at\\h+\\S+\\([^)]*\\)|Caused by:|Suppressed:|\\.\\.\\. \\d+ more|(?:[\\w$]+\\.)+[\\w$]+(?:Exception|Error)\\b)");
    private static final Pattern EXCEPTION = Pattern.compile("\\b[\\w$]+(?:Exception|Error)\\b");
    private static final Pattern OMITTED = Pattern.compile(
        "\\h+(?:\\.{3}|…)\\h*\\([가-힣0-9 ]{0,60}(?:로그|스택 트레이스)(?: 생략)?\\)\\h*(?:\\.{3}|…)?$");
    private static final Pattern GENERIC_QUESTION = Pattern.compile(
        "(?:이거\\s*)?(?:왜\\s*안\\s*되는지|원인[을이]?)\\s*(?:찾아|알려)\\s*(?:줘요?|주세요)[.!?]*");

    static boolean isLine(String line) {
        return ENTRY.matcher(line).find() || FRAME.matcher(line).find();
    }

    boolean present() {
        return !lines.isEmpty();
    }

    boolean isGenericQuestion(String sentence) {
        return present() && GENERIC_QUESTION.matcher(sentence).matches();
    }

    String subject() {
        return lines.stream().flatMap(line -> EXCEPTION.matcher(line).results())
            .map(match -> match.group()).findFirst().orElse("로그 오류");
    }

    List<String> evidence() {
        boolean failure = lines.stream().anyMatch(line -> line.matches(".*\\b(?:ERROR|FATAL|WARN)\\b.*"));
        var evidence = lines.stream().map(line -> OMITTED.matcher(line).replaceFirst(""))
            .filter(line -> !line.endsWith(" INFO") && !line.equals("INFO"))
            .filter(line -> !failure || !line.matches(".*\\b(?:INFO|DEBUG|TRACE)\\b.*")
                || line.matches(".*(?:=|<[A-Z_]+_\\d+>|Exception|Error|\\b[45]\\d\\d\\b).*"))
            .distinct().toList();
        return evidence.isEmpty() ? lines : evidence;
    }
}
