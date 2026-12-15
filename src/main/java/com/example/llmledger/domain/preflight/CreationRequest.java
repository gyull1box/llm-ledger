package com.example.llmledger.domain.preflight;

import static com.example.llmledger.domain.preflight.PreflightPolicy.rule;
import static com.example.llmledger.domain.preflight.PreflightPolicy.text;

import java.util.ArrayList;
import java.util.List;

/** A verb selects the task. The object alone is not evidence about the desired result. */
record CreationRequest(String object, boolean action, boolean purpose, boolean audience, boolean environment,
                       boolean substance, boolean incomplete, List<String> fields) {
    CreationRequest {
        fields = List.copyOf(fields);
    }

    static CreationRequest inspect(List<String> clauses) {
        boolean action = false, purpose = false, audience = false, environment = false, substance = false, empty = false;
        String object = "";
        var fields = new ArrayList<String>();
        for (String clause : clauses) {
            var label = rule("create.named").matcher(clause);
            boolean named = label.find();
            if (named) {
                String value = clause.substring(label.end()).strip();
                if (value.isBlank() || rule("field.empty").matcher(value).matches()) {
                    empty = true;
                    continue;
                }
                fields.add(clause);
            }
            boolean style = rule("create.cosmetic").matcher(clause).find();
            var verb = rule("create.action").matcher(clause);
            boolean requested = !named && verb.find();
            if (requested) {
                action = true;
                String phrase = rule("create.tail").matcher(clause.substring(0, verb.start()).strip()).replaceFirst("").strip();
                if (!phrase.isEmpty() && object.isEmpty()) object = phrase;
            }
            if (style && !rule("create.evidence").matcher(clause).find()) continue;
            boolean reader = rule("create.audience").matcher(clause).find();
            boolean setting = rule("create.environment").matcher(clause).find()
                || ImplementationContext.Field.ENVIRONMENT.present(clause);
            audience |= reader;
            environment |= setting;
            purpose |= rule("create.purpose").matcher(clause).find() || clause.startsWith("용도:") || clause.startsWith("목적:");
            substance |= rule("create.evidence").matcher(clause).find()
                || named && !setting && !reader && rule("create.context").matcher(clause).find()
                || !requested && !named && !setting && !reader && clause.matches(".*(?:\\s+\\S+|[0-9]+).*")
                    && !rule("prompt.vague").matcher(clause).find() && !rule("ask.generic").matcher(clause).matches();
        }
        return new CreationRequest(object, action, purpose, audience, environment, substance, empty, fields);
    }

    boolean needsDetails() {
        return incomplete || !substance && !purpose && !(audience && rule("create.communication").matcher(object).find());
    }

    List<String> guides() {
        var guides = new ArrayList<String>();
        if (!purpose) guides.add(text("guide.purpose"));
        if (!audience) guides.add(text("guide.reader"));
        if (!substance) guides.add(text("guide.facts"));
        if (!environment) guides.add(text("guide.setting"));
        guides.add(text("guide.limits"));
        return guides;
    }

    boolean labeledOnly(List<String> clauses) {
        return action && !object.isBlank() && !fields.isEmpty() && fields.size() + 1 == clauses.size();
    }
}
