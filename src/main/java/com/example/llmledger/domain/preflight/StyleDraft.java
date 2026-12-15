package com.example.llmledger.domain.preflight;

import com.example.llmledger.domain.preflight.PromptQuote.Feedback;
import com.example.llmledger.domain.preflight.PromptQuote.Quality;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static com.example.llmledger.domain.preflight.FeedbackType.*;
import static com.example.llmledger.domain.preflight.PreflightPolicy.rule;
import static com.example.llmledger.domain.preflight.PreflightPolicy.text;

/** A preview can contain blanks. Only the completed document enters cost comparison as a candidate. */
final class StyleDraft {
    private StyleDraft() {}

    static Optional<PromptRules.Result> review(PromptRules.Classified input, int budget) {
        var list = input.instructions();
        var styles = list.restrictions().stream().filter(StyleDirective::writingPreference).toList();
        if (styles.isEmpty() || list.tasks().size() > 1 || input.context().requested() || input.architecture()) {
            return Optional.empty();
        }
        var conditions = new ArrayList<String>();
        for (String item : list.restrictions()) {
            conditions.add(StyleDirective.isStyle(item) || item.startsWith("작성 기준: ") ? item : "필수 조건: " + item);
        }
        List<String> context = new ArrayList<>();
        String task = list.tasks().isEmpty() ? "" : list.tasks().getFirst();
        boolean reader = false;
        for (String clause : list.context()) {
            var field = rule("style.field").matcher(clause);
            if (!field.matches()) return Optional.empty();
            String value = field.group(2).strip();
            if (value.isBlank() || rule("field.empty").matcher(value).matches()) continue;
            if (field.group(1).equals("독자") || field.group(1).equals("대상")) {
                reader = true;
                context.add("독자: " + value);
            } else {
                if (!task.isBlank()) context.add("주제: " + value);
                else task = PromptDetails.requirement(value);
            }
        }
        boolean missing = list.lacksSubject() || task.isBlank() || rule("ask.generic").matcher(task).matches()
            || task.matches("^(?:글|문서|내용|주제|이거|그거)?\\s*(?:작성|설명|생성|정리|요약)?$");
        String summary = text("style.transformed").formatted(styles.size());
        var brief = new ExecutionBrief(text("style.role"), context, missing ? text("style.missing") : task,
            conditions, summary);
        var feedback = new ArrayList<>(input.prepared().feedback());
        styles.forEach(s -> feedback.add(new Feedback(STYLE_CONSTRAINT, s)));
        feedback.add(new Feedback(CONTEXT_REORDERED, summary));
        if (!missing) {
            return Optional.of(new PromptRules.Result(brief.markdown(), Math.min(budget, Math.max(300, budget / 2)),
                new Quality(85, 100), feedback));
        }
        feedback.add(new Feedback(BROAD_REQUEST, text("style.prompt")));
        feedback.add(new Feedback(MISSING_CONSTRAINTS, text("style.incomplete")));
        feedback.add(new Feedback(PROMPT_TEMPLATE, brief.markdown()));
        feedback.add(new Feedback(CLARIFICATION_QUESTION, text("style.question")));
        feedback.add(new Feedback(GUIDE_EXAMPLE, text("style.task")));
        if (!reader) {
            feedback.add(new Feedback(CLARIFICATION_QUESTION, text("style.audience")));
            feedback.add(new Feedback(GUIDE_EXAMPLE, text("style.reader")));
        }
        return Optional.of(new PromptRules.Result(input.prepared().input().protectedText(), budget, new Quality(75, 75), feedback));
    }
}
