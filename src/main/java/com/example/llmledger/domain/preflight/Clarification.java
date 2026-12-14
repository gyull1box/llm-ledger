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
    private static final Pattern FILLER = rule("ask.filler");
    private static final Pattern ACTION = rule("ask.action");
    private static final Pattern FAILURE = rule("ask.failure");
    private static final Pattern NEEDS_SOURCE = rule("ask.needs-source");

    private Clarification() {}

    static Optional<PromptRules.Result> assess(PromptRules.Classified classified, int maxTokens) {
        var prepared = classified.prepared();
        if (prepared.input().code().hasCode() || prepared.log().present()) {
            return Optional.empty();
        }
        boolean unspecified = prepared.sentences().stream().allMatch(sentence -> {
            String clause = FILLER.matcher(sentence).replaceFirst("").replaceAll("[\\s.!?。！？;,]", "");
            return clause.isEmpty() || ACTION.matcher(clause).matches() || FAILURE.matcher(clause).matches();
        });
        if (unspecified || !classified.context().requested() && classified.context().incomplete()) {
            return Optional.of(request(prepared, maxTokens, text("ask.unspecified")));
        }
        if (classified.context().needsDetails() && !classified.architecture()) {
            return Optional.of(implementation(prepared, classified.context(), maxTokens));
        }
        return Optional.empty();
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
