package com.example.llmledger.domain.preflight;

import static com.example.llmledger.domain.preflight.PreflightPolicy.rule;
import static com.example.llmledger.domain.preflight.PreflightPolicy.text;

import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Evidence is collected across clauses. An unfilled suggestion is never evidence. */
record ImplementationContext(boolean requested, Set<Field> provided, boolean incomplete) {
    enum Field {
        BACKGROUND, ENVIRONMENT, SCOPE, IO, EXCEPTION;

        private final String key = "field." + name().toLowerCase(Locale.ROOT);

        String label() {
            return text(key);
        }

        String guide() {
            return label() + ": [" + text(key + ".hint") + "]";
        }

        boolean present(String clause) {
            return rule(key).matcher(clause).find();
        }
    }

    ImplementationContext {
        provided = Set.copyOf(provided);
    }

    static ImplementationContext analyze(PromptRules.Prepared prepared) {
        var fields = EnumSet.noneOf(Field.class);
        boolean requested = false;
        boolean incomplete = false;
        for (String clause : prepared.sentences()) {
            var label = rule("field.label").matcher(clause);
            if (label.find()) {
                String value = clause.substring(label.end()).strip();
                if (value.isEmpty() || rule("field.empty").matcher(value).matches()) {
                    incomplete = true;
                    continue;
                }
            } else if (subject(clause) != null) {
                requested = true;
            }
            for (var field : Field.values()) {
                if (field.present(clause)) fields.add(field);
            }
        }
        return new ImplementationContext(requested && !prepared.input().code().hasCode() && !prepared.log().present(),
            fields, incomplete);
    }

    boolean needsDetails() {
        return requested && (incomplete || provided.stream().noneMatch(field -> rule("task.sufficient").matcher(field.name()).matches()));
    }

    Stream<Field> missing() {
        return Stream.of(Field.values()).filter(field -> !provided.contains(field));
    }

    String evidence() {
        return Stream.of(Field.values()).filter(provided::contains).map(Field::label).collect(Collectors.joining(", "));
    }

    static boolean labeled(String clause) {
        return rule("field.label").matcher(clause).find();
    }

    private static String subject(String clause) {
        var action = rule("task.action").matcher(clause);
        int end;
        if (action.find()) {
            end = action.start("artifact") < 0 ? action.start() : action.end("artifact");
        } else {
            var extension = rule("task.extension").matcher(clause);
            if (!extension.find() || !rule("task.implied").matcher(clause).find()) return null;
            end = extension.start();
        }
        return rule("task.object").matcher(clause.substring(0, end).strip()).replaceFirst("");
    }

    // A requested behavior can itself be an imperative. It must never replace the feature as the goal.
    PromptDetails.Details details(List<String> clauses) {
        var goals = new LinkedHashSet<String>();
        var constraints = new LinkedHashSet<String>();
        for (String clause : clauses) {
            boolean labeled = labeled(clause);
            String subject = labeled ? null : subject(clause);
            if (subject != null) {
                if (!subject.isBlank()) goals.add(subject);
                continue;
            }
            String requirement = PromptDetails.requirement(clause);
            if (requirement.isBlank()) continue;
            if (labeled) {
                constraints.add(requirement);
                continue;
            }
            String label = rule("detail.required").matcher(clause).find() ? text("label.required")
                : Field.EXCEPTION.present(clause) ? Field.EXCEPTION.label()
                : Field.IO.present(clause) ? text("label.behavior")
                : Field.BACKGROUND.present(clause) ? Field.BACKGROUND.label()
                : Field.ENVIRONMENT.present(clause) ? Field.ENVIRONMENT.label()
                : text("label.constraint");
            constraints.add(label + ": " + requirement);
        }
        String purpose = (String.join(" · ", goals) + " " + text("intent.implementation")).strip();
        return new PromptDetails.Details(purpose, List.copyOf(constraints), List.copyOf(clauses), "");
    }
}
