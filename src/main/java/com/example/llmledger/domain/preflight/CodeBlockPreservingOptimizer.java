package com.example.llmledger.domain.preflight;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class CodeBlockPreservingOptimizer {
    // Match closing fences on their own line so backticks in a code literal stay inside the block.
    private static final Pattern FENCED_BLOCK = Pattern.compile(
        "(?m)(?:^[ \\t]*)?(?<!`)(?<fence>`{3,}+)(?!`)"
            + "(?:[^\\r\\n`]*\\R(?s:.*?)^[ \\t]*\\k<fence>`*(?!`)[ \\t]*(?=\\R|$)"
            + "|[^\\r\\n]*?\\k<fence>`*(?!`))");

    private CodeBlockPreservingOptimizer() {}

    static SeparatedPrompt extract(String original) {
        var matcher = FENCED_BLOCK.matcher(original);
        if (!matcher.find()) {
            return new SeparatedPrompt(original, "", List.of());
        }

        String markerPrefix = "__CODE_BLOCK_";
        while (original.contains(markerPrefix)) {
            markerPrefix = "_" + markerPrefix;
        }
        var blocks = new ArrayList<String>();
        var marked = new StringBuilder();
        do {
            matcher.appendReplacement(marked, Matcher.quoteReplacement(markerPrefix + blocks.size() + "__"));
            blocks.add(matcher.group());
        } while (matcher.find());
        matcher.appendTail(marked);

        return new SeparatedPrompt(marked.toString(), markerPrefix, List.copyOf(blocks));
    }

    record SeparatedPrompt(String marked, String markerPrefix, List<String> blocks) {
        boolean hasCode() {
            return !blocks.isEmpty();
        }

        String prose(String text) {
            return hasCode() ? markers().matcher(text).replaceAll("\n") : text;
        }

        String proseBoundaries() {
            if (!hasCode()) {
                return marked;
            }
            // Pasted snippets can represent the breaks next to a fence as literal JSON-style escapes.
            return marked.replaceAll("(?:\\\\r)?\\\\n(?=" + Pattern.quote(markerPrefix) + ")", "\n")
                .replaceAll("(" + Pattern.quote(markerPrefix) + "[0-9]+__)(?:\\\\r)?\\\\n", "$1\n");
        }

        String restoreInPlace(String text) {
            return hasCode() ? markers().matcher(text).replaceAll(hit ->
                Matcher.quoteReplacement(blocks.get(Integer.parseInt(hit.group(1))))) : text;
        }

        private Pattern markers() {
            return Pattern.compile(Pattern.quote(markerPrefix) + "([0-9]+)__");
        }

        PromptRules.Result appendCode(PromptRules.Result optimized) {
            if (!hasCode()) {
                return optimized;
            }
            String prompt = optimized.prompt() + "\n\n### 대상 코드\n\n" + String.join("\n\n", blocks);
            return new PromptRules.Result(prompt, optimized.maxTokens(), optimized.quality(), optimized.feedback());
        }
    }
}
