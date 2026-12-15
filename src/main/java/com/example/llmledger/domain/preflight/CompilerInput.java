package com.example.llmledger.domain.preflight;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import static com.example.llmledger.domain.preflight.PreflightPolicy.rule;

/** Split already masked input once. No data line is sent to the command parser. */
record CompilerInput(String instructions, List<String> data, boolean code, boolean log) {
    private static final Pattern SOURCE = Pattern.compile(
        "(?im)(?:^|(?<=[.!?。！？])\\h+)(?:#\\h+Input (?:Data|Draft)\\h*\\R|"
            + "(?:원문|인용문|본문|자료|초안|입력\\h*(?:자료|데이터)|로그|코드|기사\\h*본문|source)\\h*[:：]\\h*)");
    private static final Pattern QUOTE = Pattern.compile(
        "(?m)“[^”]+”|‘[^’]+’|「[^」]+」|\"[^\"\\r\\n]+\"|(?<!\\w)'[^'\\r\\n]+'(?!\\w)|^\\h*>[^\\r\\n]*");
    private static final Pattern LINE = Pattern.compile("(?m)^([^\\r\\n]*)(\\R|$)");
    private static final Pattern REPEATED_INFO = Pattern.compile(
        "(?m)^(\\h*(?:TRACE|DEBUG|INFO)\\h+[^\\r\\n]*)(\\R)(?:\\1\\2(?=\\1)){2,}+\\1(?=\\R|\\z)");

    CompilerInput {
        data = List.copyOf(data);
    }

    // Fold only consecutive, byte-identical informational records. Preserve diagnostic lines and quoted data.
    List<String> outputData() {
        if (!log || code || instructions.matches("(?s).*(?:그대로|보존|원본|생략 없이|누락 없이|전부|원문|번역|횟수 집계).*")) return data;
        return data.stream().map(block -> {
            if (!DiagnosticLog.isLine(block)) return block;
            return REPEATED_INFO.matcher(block).replaceAll(hit -> {
                int count = (hit.group().length() + hit.group(2).length()) / (hit.group(1).length() + hit.group(2).length());
                return java.util.regex.Matcher.quoteReplacement(hit.group(1) + " [동일 행 " + count + "회]");
            });
        }).toList();
    }

    static CompilerInput isolate(PromptRules.ProtectedPrompt input) {
        var code = input.code();
        String marked = code.proseBoundaries();
        var source = SOURCE.matcher(marked);
        String payload = "";
        boolean log = false;
        if (source.find()) {
            String tail = marked.substring(source.end());
            if (tail.startsWith("\r\n")) tail = tail.substring(2);
            else if (tail.startsWith("\n")) tail = tail.substring(1);
            if (!tail.isBlank() && (!rule("field.empty").matcher(tail.strip()).matches()
                    || tail.strip().matches("\\[(?:PII|REDACTED)_[A-Z_0-9]+]"))) {
                payload = code.restoreInPlace(tail);
                log = source.group().contains("로그");
            }
            marked = marked.substring(0, source.start());
        }
        var data = new ArrayList<String>();
        var commands = new StringBuilder();
        var records = new StringBuilder();
        var lines = LINE.matcher(marked);
        while (lines.find()) {
            String line = lines.group(1);
            if (DiagnosticLog.isLine(line) || InstructionList.isData(line.strip())
                    || line.stripLeading().startsWith(">")) {
                log |= DiagnosticLog.isLine(line);
                records.append(lines.group());
                continue;
            }
            if (!records.isEmpty()) {
                data.add(code.restoreInPlace(records.toString().replaceFirst("\\R\\z", "")));
                records.setLength(0);
            }
            var embedded = Pattern.compile((code.hasCode() ? Pattern.quote(code.markerPrefix()) + "\\d+__|" : "")
                + QUOTE.pattern()).matcher(line);
            commands.append(embedded.replaceAll(match -> {
                data.add(code.restoreInPlace(match.group()));
                return " ";
            })).append('\n');
        }
        if (!records.isEmpty()) data.add(code.restoreInPlace(records.toString().replaceFirst("\\R\\z", "")));
        if (!payload.isEmpty()) data.add(payload);
        return new CompilerInput(commands.toString().strip(), data, code.hasCode(), log);
    }
}
