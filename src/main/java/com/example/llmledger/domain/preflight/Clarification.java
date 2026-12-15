package com.example.llmledger.domain.preflight;

import static com.example.llmledger.domain.preflight.PreflightPolicy.rule;
import static com.example.llmledger.domain.preflight.PreflightPolicy.text;

import com.example.llmledger.domain.preflight.PromptQuote.Feedback;
import com.example.llmledger.domain.preflight.PromptQuote.Quality;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/** Decide whether the request has enough information before generating a candidate or reducing its budget. */
public final class Clarification {
    private static final Pattern NEEDS_SOURCE = rule("ask.needs-source");

    private Clarification() {}

    static Optional<PromptRules.Result> essential(PromptRules.Classified classified, int maxTokens) {
        var prepared = classified.prepared();
        if (RequestClarity.inconsistent(prepared.sentences())) {
            return Optional.of(guide(prepared, maxTokens, "ask.incompatible", "ask.priority", List.of(text("guide.limits"))));
        }
        if (prepared.input().code().hasCode() || prepared.log().present()
                || rule("prompt.heading").matcher(prepared.prose()).find()) return Optional.empty();
        var tasks = classified.instructions();
        if (prepared.prose().matches("(?s)^(?:원문|본문|입력\\s*자료|데이터)\\s*[:：].*")
                && tasks.tasks().isEmpty()) {
            return Optional.of(missingTask(prepared, maxTokens));
        }
        if (tasks.refined() && tasks.tasks().isEmpty() && tasks.context().isEmpty()) {
            return Optional.of(guide(prepared, maxTokens, "ask.unclear", "ask.source",
                List.of(text("guide.subject"), text("guide.task"))));
        }
        return Optional.empty();
    }

    private static PromptRules.Result missingTask(PromptRules.Prepared prepared, int maxTokens) {
        var feedback = new ArrayList<>(prepared.feedback());
        feedback.add(new Feedback(FeedbackType.BROAD_REQUEST, "입력 자료는 있지만 수행할 작업이 없습니다."));
        feedback.add(new Feedback(FeedbackType.CLARIFICATION_QUESTION, "제공한 자료로 어떤 작업을 수행할까요?"));
        feedback.add(new Feedback(FeedbackType.GUIDE_EXAMPLE, text("guide.task")));
        return new PromptRules.Result(prepared.input().protectedText(), maxTokens, new Quality(75, 75), feedback);
    }

    static Optional<PromptRules.Result> assess(PromptRules.Classified classified, int maxTokens) {
        var prepared = classified.prepared();
        if (prepared.input().code().hasCode() || prepared.log().present()) {
            return Optional.empty();
        }
        var focus = classified.focus();
        var creation = classified.creation();
        var list = classified.instructions();
        if (list.missingSource() && !list.tasks().isEmpty()) {
            var notes = new ArrayList<>(prepared.feedback());
            notes.add(new Feedback(FeedbackType.BROAD_REQUEST, "작업에 필요한 원문이 빠져 있습니다. 원문을 추가한 뒤 다시 검토해 주세요."));
            notes.add(new Feedback(FeedbackType.CONTEXT_REORDERED, "자료 가공 · 요청 작업 " + list.tasks().size() + "개 구분, 원문 입력 대기"));
            notes.add(new Feedback(FeedbackType.MISSING_CONSTRAINTS, String.join("\n", list.numbered())));
            notes.add(new Feedback(FeedbackType.PROMPT_TEMPLATE, list.sourcePrompt("")));
            notes.add(new Feedback(FeedbackType.CLARIFICATION_QUESTION, "작업에 사용할 원문을 붙여 주시겠어요?"));
            notes.add(new Feedback(FeedbackType.GUIDE_EXAMPLE, "원문: [작업에 사용할 실제 내용]"));
            return Optional.of(new PromptRules.Result(prepared.input().protectedText(), maxTokens, new Quality(75, 75), notes));
        }
        if (!rule("prompt.heading").matcher(prepared.prose()).find()) {
            var writing = StyleDraft.review(classified, maxTokens);
            if (writing.isPresent()) return writing;
        }
        if (list.constraintsOnly() || list.lacksSubject() || RequestClarity.onlyRestrictions(prepared.sentences())) {
            return Optional.of(guide(prepared, maxTokens, "ask.restrictions", "ask.unclear-detail",
                List.of(text("guide.task"), text("guide.subject"))));
        }
        boolean needsScope = classified.architecture() ? !rule("create.scope").matcher(prepared.prose()).find()
            : !classified.context().requested();
        if (creation.action() && needsScope && !list.structured()
                && (focus.grounded() || !rule("prompt.code").matcher(prepared.prose()).find())
                && !rule("prompt.heading").matcher(prepared.prose()).find() && creation.needsDetails()) {
            return Optional.of(guide(prepared, maxTokens, "ask.create",
                creation.incomplete() ? "ask.incomplete" : "ask.create-detail", creation.guides()));
        }
        if (!focus.grounded() || !classified.context().requested() && classified.context().incomplete()) {
            if (focus.hasOutcome()) {
                var feedback = List.of(new Feedback(FeedbackType.BROAD_REQUEST, text("ask.topic")),
                    new Feedback(FeedbackType.MISSING_CONSTRAINTS, text("ask.context")),
                    new Feedback(FeedbackType.GUIDE_EXAMPLE, text("guide.subject")),
                    new Feedback(FeedbackType.GUIDE_EXAMPLE, text("guide.situation")),
                    new Feedback(FeedbackType.GUIDE_EXAMPLE, text("guide.goal")));
                return Optional.of(new PromptRules.Result(prepared.input().protectedText(), maxTokens,
                    new Quality(75, 75), feedback));
            }
            return Optional.of(request(prepared, maxTokens, text("ask.unspecified")));
        }
        if (classified.context().needsDetails() && !classified.architecture()) {
            return Optional.of(implementation(prepared, classified.context(), maxTokens));
        }
        if (RequestClarity.uncertain(classified)) {
            return Optional.of(guide(prepared, maxTokens, "ask.unclear", "ask.unclear-detail",
                List.of(text("guide.subject"), text("guide.task"), text("guide.situation"))));
        }
        return Optional.empty();
    }

    private static PromptRules.Result guide(PromptRules.Prepared prepared, int maxTokens,
            String reason, String detail, List<String> fields) {
        var feedback = new ArrayList<Feedback>();
        feedback.add(new Feedback(FeedbackType.BROAD_REQUEST, text(reason)));
        feedback.add(new Feedback(FeedbackType.MISSING_CONSTRAINTS, text(detail)));
        if (reason.equals("ask.incompatible"))
            feedback.add(new Feedback(FeedbackType.CLARIFICATION_QUESTION, "서로 충돌하는 조건 중 어느 기준을 우선할까요?"));
        fields.forEach(field -> feedback.add(new Feedback(FeedbackType.GUIDE_EXAMPLE, field)));
        return new PromptRules.Result(prepared.input().protectedText(), maxTokens, new Quality(75, 75), feedback);
    }

    private static PromptRules.Result implementation(PromptRules.Prepared prepared, ImplementationContext context, int maxTokens) {
        var feedback = new ArrayList<Feedback>();
        feedback.add(new Feedback(FeedbackType.BROAD_REQUEST, text("ask.implementation")));
        String known = context.evidence();
        String detail = known.isEmpty() ? text("ask.background") : text("ask.known").formatted(known);
        feedback.add(new Feedback(FeedbackType.MISSING_CONSTRAINTS,
            detail + text(context.incomplete() ? "ask.incomplete" : "ask.behavior")));
        context.missing().forEach(field -> feedback.add(new Feedback(FeedbackType.GUIDE_EXAMPLE, field.guide())));
        return new PromptRules.Result(prepared.input().protectedText(), maxTokens, new Quality(75, 75), feedback);
    }

    public static List<Feedback> generalGuides() {
        return List.of(
            new Feedback(FeedbackType.GUIDE_EXAMPLE, text("guide.scope")),
            new Feedback(FeedbackType.GUIDE_EXAMPLE, text("guide.requirement")),
            new Feedback(FeedbackType.GUIDE_EXAMPLE, text("guide.audience")),
            new Feedback(FeedbackType.GUIDE_EXAMPLE, text("guide.task")));
    }

    static PromptRules.Result unparsed(PromptRules.Prepared prepared, int maxTokens) {
        if (!prepared.log().present() && !prepared.input().code().hasCode()) {
            return guide(prepared, maxTokens, "ask.unparsed", "ask.source",
                List.of(text("guide.subject"), text("guide.requirement"), text("guide.task")));
        }
        return request(prepared, maxTokens, text("ask.unparsed"));
    }

    private static PromptRules.Result request(PromptRules.Prepared prepared, int maxTokens, String reason) {
        var feedback = new ArrayList<Feedback>();
        feedback.add(new Feedback(FeedbackType.BROAD_REQUEST, reason));
        boolean document = NEEDS_SOURCE.matcher(prepared.prose()).find();
        feedback.add(new Feedback(FeedbackType.MISSING_CONSTRAINTS, document
            ? text("ask.source")
            : text("ask.failure")));
        if (!document) {
            feedback.add(new Feedback(FeedbackType.GUIDE_EXAMPLE, text("guide.environment")));
            feedback.add(new Feedback(FeedbackType.GUIDE_EXAMPLE, text("guide.change")));
        }
        feedback.addAll(generalGuides());
        return new PromptRules.Result(prepared.input().protectedText(), maxTokens, new Quality(75, 75), feedback);
    }
}
