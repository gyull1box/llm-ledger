package com.example.llmledger.domain.preflight;

import static com.example.llmledger.domain.preflight.PreflightPolicy.rule;
import static com.example.llmledger.domain.preflight.PreflightPolicy.text;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Pattern;

/** An output, a style or a request verb cannot establish the subject of a task.
 * Inspect all clauses before deciding, so supporting facts can precede or follow the request. */
record RequestFocus(boolean grounded, List<String> outcomes, List<String> facts) {
    private static final Pattern MODIFIERS = Pattern.compile("^(?:" + rule("ask.modifier") + ")++|(?:"
        + rule("ask.modifier") + ")$");
    private static final Pattern REFERENCE = Pattern.compile("^" + rule("ask.generic"));
    private static final Pattern STYLE = Pattern.compile("^" + rule("ask.format") + "|" + rule("ask.format") + "$");

    RequestFocus {
        outcomes = List.copyOf(outcomes);
        facts = List.copyOf(facts);
    }

    static RequestFocus inspect(PromptRules.Prepared input) {
        if (input.input().code().hasCode() || input.log().present()) {
            return new RequestFocus(true, List.of(), List.of());
        }
        var outputs = new LinkedHashSet<String>();
        var facts = new ArrayList<String>();
        boolean grounded = false;
        for (String sentence : input.sentences()) {
            var label = rule("field.label").matcher(sentence);
            String value = label.find() ? sentence.substring(label.end()).strip() : sentence;
            if (value.isEmpty() || rule("field.empty").matcher(value).matches()) continue;
            if (rule("ask.metadata").matcher(sentence).find()) {
                facts.add(sentence);
                continue;
            }
            // Only use this reduced string for evidence checks. Keep the source for rendering.
            String compact = rule("ask.blank").matcher(value).replaceAll("");
            String withoutFiller = rule("ask.filler").matcher(value).replaceFirst("");
            if (rule("ask.failure").matcher(rule("ask.blank").matcher(withoutFiller).replaceAll("")).matches()) continue;
            String remainder = rule("ask.action").matcher(compact).replaceFirst("");
            remainder = STYLE.matcher(remainder).replaceAll("");
            var count = rule("ask.count").matcher(remainder);
            String quantity = count.find() ? " " + count.group("count") : "";
            remainder = count.replaceFirst("");
            remainder = MODIFIERS.matcher(remainder).replaceAll("");
            remainder = REFERENCE.matcher(remainder).replaceFirst("");
            remainder = rule("ask.filler").matcher(remainder).replaceFirst("");
            if (remainder.isEmpty() || rule("ask.generic").matcher(remainder).matches()) continue;
            String noun = rule("ask.particle").matcher(remainder).replaceFirst("");
            if (rule("ask.deliverable").matcher(noun).matches()) {
                outputs.add(originalPhrase(value, noun) + quantity);
                continue;
            }
            grounded = true;
            facts.add(sentence);
        }
        return new RequestFocus(grounded, List.copyOf(outputs), facts);
    }

    boolean hasOutcome() {
        return !outcomes.isEmpty();
    }

    private static String originalPhrase(String value, String noun) {
        int start = value.indexOf(noun.charAt(0));
        while (start >= 0) {
            int end = start;
            int matched = 0;
            while (end < value.length() && matched < noun.length()) {
                char c = value.charAt(end++);
                if (!Character.isWhitespace(c) && c != noun.charAt(matched++)) break;
                if (matched == noun.length()) return value.substring(start, end);
            }
            start = value.indexOf(noun.charAt(0), start + 1);
        }
        return noun;
    }

    boolean requestsSuggestions() {
        return hasOutcome() && outcomes.stream().noneMatch(noun -> rule("ask.diagnostic").matcher(noun).matches());
    }

    PromptDetails.Details details(List<String> sentences) {
        String subject = "";
        var conditions = new LinkedHashSet<String>();
        for (String fact : facts) {
            var target = rule("ask.subject").matcher(fact);
            if (target.find() && subject.isEmpty()) {
                subject = fact.substring(target.end()).strip() + " ";
                continue;
            }
            String condition = PromptDetails.requirement(rule("ask.measurement").matcher(fact).replaceFirst(text("ask.over")).strip());
            if (!condition.isBlank()) {
                conditions.add(ImplementationContext.labeled(fact) ? condition : text("label.situation") + condition);
            }
        }
        String goal = subject + String.join(" · ", outcomes) + " " + text("intent.outcome");
        return new PromptDetails.Details(goal, List.copyOf(conditions), List.copyOf(sentences), "");
    }
}
