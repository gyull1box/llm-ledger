package com.example.llmledger.domain.preflight;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import com.example.llmledger.domain.preflight.PromptQuote.Feedback;
import com.example.llmledger.domain.preflight.PromptQuote.Quality;

import static com.example.llmledger.domain.preflight.FeedbackType.*;
import static com.example.llmledger.domain.preflight.PreflightPolicy.rule;
import static com.example.llmledger.domain.preflight.PreflightPolicy.text;

/** Separate a reference to evidence from actual supplied data before asking for clarification. */
record EvidenceRequest(String reference, List<String> facts, List<String> constraints, List<String> data) {
    EvidenceRequest {
        facts = List.copyOf(facts);
        constraints = List.copyOf(constraints);
        data = List.copyOf(data);
    }

    static Optional<EvidenceRequest> extract(PromptRules.Prepared prepared) {
        String prose = prepared.prose();
        if (rule("prompt.heading").matcher(prose).find()) return Optional.empty();
        var referenced = rule("evidence.reference").matcher(prose);
        if (!referenced.find() || !rule("evidence.symptom").matcher(prose).find()
                || !rule("evidence.diagnose").matcher(prose).find()) return Optional.empty();
        String name = referenced.group(1);
        var facts = new LinkedHashSet<String>();
        var limits = new LinkedHashSet<String>();
        var data = new ArrayList<String>();
        boolean hasSymptom = false;
        for (String line : prose.lines().toList()) {
            var field = rule("evidence.field").matcher(line.strip());
            if (field.matches()) {
                var value = field.group(1).strip();
                if (!value.isBlank() && !rule("field.empty").matcher(value).matches()) data.add(value);
                continue;
            }
            for (String raw : rule("prompt.sentences").split(line)) {
                String clause = rule("evidence.plea").matcher(raw.strip()).replaceFirst("").replaceFirst("[.!?。！？]+$", "");
                var ref = rule("evidence.reference").matcher(clause);
                if (ref.find()) {
                    String command = clause.substring(ref.start());
                    if (command.matches(".*(?:살려|복구|해결|고쳐|조치|정상화).*")) limits.add(text("evidence.recover"));
                    String directive = command.replaceFirst("^.*?(?:보고|보면서|바탕으로|토대로|참고해서)\\s*", "")
                        .replaceFirst("^(?:빨리|제발|좀)\\s*", "");
                    if (directive.matches(".*(?:\\d|<|금지|제외|말고|[가-힣]+로\\s+정리).*")) {
                        limits.add(PromptDetails.requirement(directive));
                    }
                    clause = clause.substring(0, ref.start()).strip().replaceFirst("(?:는데|,)$", "");
                }
                if (clause.isBlank()) continue;
                var report = rule("evidence.report").matcher(clause);
                if (report.matches()) {
                    limits.add(report.group(1) + " " + report.group(2) + "용 요약 포함");
                    continue;
                }
                var previous = rule("evidence.previously").matcher(clause);
                if (previous.find()) {
                    facts.add("이전 상태: " + previous.group(1) + " 정상 동작");
                    clause = clause.substring(previous.end()).strip();
                }
                boolean symptom = rule("evidence.symptom").matcher(clause).find();
                hasSymptom |= symptom;
                String fact = PromptDetails.requirement(clause
                    .replaceFirst("(?:터졌|죽었|깨졌)(?:어요|습니다|어|네요)?$", "장애 발생")
                    .replaceFirst("멈췄(?:어요|습니다|어|네요)?$", "작동 중단")
                    .replaceFirst("끊겼(?:어요|습니다|어|네요)?$", "연결 끊김")
                    .replaceFirst("에\\s+갑자기\\s+", " ")
                    .replaceFirst("([가-힣A-Za-z0-9]+)[이가]\\s+(?=\\S+\\s|장애 발생|작동 중단)", "$1 "));
                if (!fact.isBlank()) facts.add((symptom ? "문제 현상: " : "조건: ") + fact);
            }
        }
        if (!hasSymptom) return Optional.empty();
        limits.add(text("evidence.basis"));
        data.addAll(prepared.log().evidence());
        data.addAll(prepared.input().code().blocks());
        var request = new EvidenceRequest(name, List.copyOf(facts), List.copyOf(limits), data);
        String output = request.markdown();
        if (rule("prompt.protected-token").matcher(prose).results().anyMatch(m -> !output.contains(m.group())))
            return Optional.empty();
        return Optional.of(request);
    }

    private String markdown() {
        String input = data.isEmpty() ? "[입력 필요: " + text("evidence.missing").formatted(reference) + "]" : String.join("\n", data);
        return new ExecutionBrief(text("evidence.role"), facts, text("evidence.task").formatted(reference),
            constraints, text("evidence.summary")).markdown() + "\n\n# Input Data\n" + input;
    }

    PromptRules.Result render(PromptRules.Prepared prepared, int budget) {
        var notes = new ArrayList<>(prepared.feedback());
        notes.add(new Feedback(CONTEXT_REORDERED, text("evidence.summary")));
        if (!data.isEmpty()) {
            return new PromptRules.Result(markdown(), Math.min(budget, Math.max(300, budget / 2)), new Quality(85, 100), notes);
        }
        notes.add(new Feedback(BROAD_REQUEST, text("evidence.pending").formatted(reference)));
        notes.add(new Feedback(PROMPT_TEMPLATE, markdown()));
        notes.add(new Feedback(CLARIFICATION_QUESTION, text("evidence.question").formatted(reference)));
        notes.add(new Feedback(GUIDE_EXAMPLE, reference + ": [" + text("evidence.missing").formatted(reference) + "]"));
        return new PromptRules.Result(prepared.input().protectedText(), budget, new Quality(75, 75), notes);
    }
}
