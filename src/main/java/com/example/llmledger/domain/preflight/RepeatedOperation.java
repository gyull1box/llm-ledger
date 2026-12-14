package com.example.llmledger.domain.preflight;

import static com.example.llmledger.domain.preflight.PreflightPolicy.rule;
import static com.example.llmledger.domain.preflight.PreflightPolicy.text;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.MatchResult;
import java.util.stream.Collectors;

/** Extract independent evidence. Neither technology names nor an example sentence select this formatter. */
record RepeatedOperation(String source, String context, String trigger, String operation, String count,
                         boolean window, boolean balance) {
    static Optional<RepeatedOperation> extract(String sentence) {
        var event = rule("repeat.operation").matcher(sentence);
        if (!event.find()) return Optional.empty();
        String before = sentence.substring(0, event.start());
        // Fall back to the normal clause formatter if a condensed event would lose other facts.
        if (rule("repeat.extra").matcher(before + " " + sentence.substring(event.end())).find()) {
            return Optional.empty();
        }
        var client = PromptDetails.DISCONNECTED_CLIENT.matcher(before);
        var when = rule("repeat.trigger").matcher(before);
        String context = "";
        String trigger;
        if (client.find()) {
            var prefix = before.substring(0, client.start());
            var stack = PromptDetails.STACK.matcher(prefix).results().map(MatchResult::group).distinct()
                .collect(Collectors.joining(" "));
            var streaming = rule("repeat.streaming").matcher(prefix);
            context = (stack + (streaming.find() ? " " + streaming.group() : "")).strip();
            trigger = text("repeat.disconnect");
        } else if (when.find()) {
            trigger = PromptDetails.requirement(when.group("trigger"));
        } else {
            return Optional.empty();
        }
        String number = event.group("count");
        String count = number == null ? "" : (Character.isDigit(number.charAt(0)) ? number
            : text("repeat.count." + number)) + text("repeat.times");
        return Optional.of(new RepeatedOperation(sentence, context, trigger, event.group("operation"), count,
            rule("repeat.window").matcher(before).find(), rule("repeat.balance").matcher(sentence).find()));
    }

    String purpose(String intent) {
        return text("repeat.purpose").formatted(context.isEmpty() ? "" : context + " ", trigger, operation,
            balance ? text("repeat.credit") : "", intent);
    }

    List<String> conditions() {
        var conditions = new ArrayList<String>();
        conditions.add(text("repeat.issue").formatted(window ? text("repeat.closed") : trigger, operation, count,
            balance ? text("repeat.effect") : ""));
        var frequency = rule("repeat.frequency").matcher(source);
        String modifier = frequency.find() ? frequency.group() + " " : "";
        if (window || !modifier.isEmpty()) {
            conditions.add(text("repeat.condition").formatted(window ? text("repeat.window") : trigger, modifier));
        }
        return conditions;
    }

    static String describe(String comparison, Set<String> stack) {
        return Arrays.stream(comparison.split(" vs ")).map(name -> PreflightPolicy.describeTechnology(name, stack))
            .collect(Collectors.joining(" vs "));
    }
}
