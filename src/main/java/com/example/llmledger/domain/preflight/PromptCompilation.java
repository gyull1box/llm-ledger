package com.example.llmledger.domain.preflight;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** JSON-only compiler view. Quote identifiers, original text and approval data stay outside this projection. */
public record PromptCompilation(@JsonProperty("detected_domain") String domain,
                                @JsonProperty("applied_rules") List<String> rules,
                                @JsonProperty("optimized_prompt") String prompt) {
    private static final Pattern TOKEN = Pattern.compile("<([A-Z_]+)_(\\d+)>");

    public PromptCompilation {
        rules = List.copyOf(rules);
    }

    public record Compilation(String status, @JsonProperty("detected_intent") String intent,
                              @JsonProperty("applied_rules") List<String> rules,
                              @JsonProperty("clarification_questions") List<String> questions,
                              @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.ALWAYS)
                              @JsonProperty("optimized_prompt") String prompt) {
        public Compilation {
            rules = List.copyOf(rules);
            questions = questions.stream().distinct().limit(2).toList();
            if (questions.isEmpty() != (prompt != null)) throw new IllegalArgumentException("Invalid compilation state");
        }
    }

    /** Project the masked decision only. Neither the source nor execution metadata is an intent. */
    public static Compilation compile(PromptQuote quote) {
        var notes = quote.feedback();
        var remoteIntent = notes.stream().filter(f -> f.type() == FeedbackType.COMPILER_INTENT).findFirst();
        if (remoteIntent.isPresent()) {
            var remoteRules = notes.stream().filter(f -> f.type() == FeedbackType.COMPILER_MODE
                || f.type() == FeedbackType.COMPILER_RULE).map(PromptQuote.Feedback::message).toList();
            var questions = notes.stream().filter(f -> f.type() == FeedbackType.CLARIFICATION_QUESTION)
                .map(PromptQuote.Feedback::message).toList();
            return new Compilation(questions.isEmpty() ? "COMPLETED" : "NEED_CLARIFICATION",
                remoteIntent.get().message(), remoteRules, questions,
                questions.isEmpty() ? quote.structuredOptimizedPrompt() : null);
        }
        boolean pending = notes.stream().anyMatch(f -> f.type() == FeedbackType.BROAD_REQUEST || f.type() == FeedbackType.COST_GUARD);
        var rules = new java.util.LinkedHashSet<String>();
        String mode = notes.stream().filter(f -> f.type() == FeedbackType.COMPILER_MODE)
            .map(PromptQuote.Feedback::message).findFirst().orElseThrow();
        rules.add(mode);
        if (notes.stream().noneMatch(f -> f.type() == FeedbackType.PII_MASKED_WARNING))
            rules.add("보안 검사 · 감지된 민감정보 없음");
        notes.stream().filter(f -> switch (f.type()) {
            case PII_MASKED_WARNING, CONTEXT_REORDERED, BOILERPLATE_REMOVED, REDUNDANCY_DETECTED,
                STYLE_CONSTRAINT, BROAD_REQUEST, COST_GUARD -> true;
            default -> false;
        }).map(f -> aliases(f.message())).forEach(rules::add);
        if (pending) {
            var questions = notes.stream().filter(f -> f.type() == FeedbackType.CLARIFICATION_QUESTION)
                .map(PromptQuote.Feedback::message).distinct().limit(2).toList();
            return new Compilation("NEED_CLARIFICATION", "작업과 대상 확인 필요", List.copyOf(rules),
                questions.isEmpty() ? List.of("꼭 필요한 범위와 출력 분량을 지정해 주시겠어요?") : questions, null);
        }
        String plan = standardize(quote.structuredOptimizedPrompt());
        var tasks = plan.lines().dropWhile(s -> !s.equals("# Task")).skip(1)
            .takeWhile(s -> !s.startsWith("#")).map(String::strip).filter(s -> !s.isEmpty())
            .toList();
        String intent = tasks.getFirst().startsWith("- ") ? tasks.stream()
            .map(s -> s.replaceFirst("^- ", "")).collect(java.util.stream.Collectors.joining(" → ")) : tasks.getFirst();
        return new Compilation("COMPLETED", intent, List.copyOf(rules), List.of(), plan);
    }

    public record Review(String status, @JsonProperty("detected_domain") String domain,
                         @JsonProperty("applied_rules") List<String> rules,
                         @JsonProperty("clarification_questions") List<String> questions,
                         @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.ALWAYS)
                         @JsonProperty("optimized_prompt") String prompt) {
        public Review {
            rules = List.copyOf(rules);
            questions = List.copyOf(questions);
        }
    }

    public static Review review(PromptQuote quote) {
        var view = from(quote);
        var notes = quote.feedback();
        boolean deferred = notes.stream().anyMatch(f -> f.type() == FeedbackType.BROAD_REQUEST || f.type() == FeedbackType.COST_GUARD);
        boolean writing = notes.stream().anyMatch(f -> f.type() == FeedbackType.STYLE_CONSTRAINT);
        String domain = writing ? "글쓰기/문서 요약" : view.domain().equals("일반 요청") ? "미정" : view.domain();
        var questions = notes.stream().filter(f -> f.type() == FeedbackType.CLARIFICATION_QUESTION)
            .map(PromptQuote.Feedback::message).distinct().toList();
        if (deferred && questions.isEmpty()) {
            questions = notes.stream().filter(f -> f.type() == FeedbackType.GUIDE_EXAMPLE)
                .map(f -> f.message().split(":", 2)[0] + " 항목에 어떤 내용을 반영할까요?").distinct().limit(2).toList();
        }
        if (!deferred) {
            String instructions = view.prompt().split("(?m)^# Input Data$", 2)[0];
            questions = Pattern.compile("\\[입력 필요: ([^\\]]+)]").matcher(instructions).results()
                .map(m -> m.group(1) + " 정보를 알려 주시겠어요?").distinct().toList();
        }
        boolean pending = deferred || !questions.isEmpty();
        var rules = new java.util.ArrayList<>(view.rules());
        notes.stream().filter(f -> f.type() == FeedbackType.STYLE_CONSTRAINT).map(PromptQuote.Feedback::message).forEach(rules::add);
        return new Review(pending ? "NEED_CLARIFICATION" : "COMPLETED", domain, rules, questions, pending ? null : view.prompt());
    }

    public static PromptCompilation from(PromptQuote quote) {
        var feedback = quote.feedback();
        var operations = feedback.stream().filter(item -> switch (item.type()) {
            case CONTEXT_REORDERED, BOILERPLATE_REMOVED, PII_MASKED_WARNING, REDUNDANCY_DETECTED,
                MISSING_CONSTRAINTS, BROAD_REQUEST, COST_GUARD, ALREADY_OPTIMIZED -> true;
            default -> false;
        }).map(item -> aliases(item.message())).distinct().toList();
        String domain = feedback.stream().filter(item -> item.type() == FeedbackType.CONTEXT_REORDERED)
            .map(item -> item.message().split(" · ", 2)[0]).findFirst().orElse("일반 요청");
        String instruction = feedback.stream().anyMatch(f -> f.type() == FeedbackType.BROAD_REQUEST || f.type() == FeedbackType.COST_GUARD)
            ? feedback.stream().filter(f -> f.type() == FeedbackType.GUIDE_EXAMPLE)
                .map(f -> "[입력 필요: " + f.message().split(":", 2)[0] + "]").distinct()
                .collect(java.util.stream.Collectors.joining("\n"))
            : quote.structuredOptimizedPrompt();
        var draft = feedback.stream().filter(f -> f.type() == FeedbackType.PROMPT_TEMPLATE).findFirst();
        boolean writing = feedback.stream().anyMatch(f -> f.type() == FeedbackType.STYLE_CONSTRAINT);
        return new PromptCompilation(writing ? "글쓰기/문서 요약" : domain, operations,
            aliases(draft.map(PromptQuote.Feedback::message).orElse(instruction)));
    }

    private static final Pattern STANDARD = Pattern.compile("\\[(?:PII|REDACTED)_[A-Z0-9_]+]");

    /** Shared public labels. Keep transport tokens private to the gateway and its streaming restorer. */
    public static Map<String, String> displayTags(String text) {
        var reserved = new java.util.HashSet<String>();
        STANDARD.matcher(text).results().forEach(hit -> reserved.add(hit.group()));
        var tags = new java.util.LinkedHashMap<String, String>();
        var counts = new java.util.HashMap<String, Integer>();
        var token = TOKEN.matcher(text);
        while (token.find()) {
            if (tags.containsKey(token.group())) continue;
            String category = category(token.group(1));
            String tag;
            do {
                int index = counts.merge(category, 1, Integer::sum);
                tag = "[" + category + (index == 1 ? "" : "_" + index) + "]";
            } while (!reserved.add(tag));
            tags.put(token.group(), tag);
        }
        return Map.copyOf(tags);
    }

    public static String standardize(String text) {
        var tags = displayTags(text);
        return TOKEN.matcher(text).replaceAll(token -> tags.get(token.group()));
    }

    private static String category(String kind) {
        return switch (kind) {
            case "ORDER_ID", "ID" -> "REDACTED_ID";
            case "HOST" -> "REDACTED_INFRA";
            case "PATH", "COLUMN", "TABLE", "DATABASE" -> "REDACTED_INFRA_" + kind;
            case "API_KEY", "PASSWORD" -> "REDACTED_SECRET";
            case "UNKNOWN" -> "REDACTED_UNKNOWN";
            default -> "PII_" + kind;
        };
    }

    private static String aliases(String text) {
        return TOKEN.matcher(text).replaceAll(token -> {
            String name = category(token.group(1));
            return "[" + name + ("1".equals(token.group(2)) ? "" : "_" + token.group(2)) + "]";
        });
    }
}
