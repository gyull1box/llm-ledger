package com.example.llmledger.domain.preflight;

import static com.example.llmledger.domain.preflight.PreflightPolicy.rule;
import static com.example.llmledger.domain.preflight.PreflightPolicy.text;

import static com.example.llmledger.domain.preflight.FeedbackType.*;

import com.example.llmledger.domain.preflight.PromptQuote.Feedback;
import com.example.llmledger.domain.preflight.PromptQuote.Quality;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Pattern;

public final class PromptRules {
    private static final Pattern SENTENCES = rule("prompt.sentences");

    private static final Pattern COURTESY = rule("prompt.courtesy");
    private static final Pattern EMOTION = rule("prompt.emotion");
    private static final Pattern HEDGE = rule("prompt.hedge");
    private static final Pattern LOOKUP_HEDGE = rule("prompt.lookup-hedge");
    private static final Pattern TELL_HEDGE = rule("prompt.tell-hedge");
    private static final Pattern VAGUE = rule("prompt.vague");
    private static final Pattern SHORT_LIMIT = rule("prompt.short-limit");
    private static final Pattern BROAD = rule("prompt.broad");
    private static final Pattern CONSTRAINT = rule("prompt.constraint");
    private static final Pattern AUDIENCE = rule("prompt.audience");
    private static final Pattern ITEM_LIMIT = rule("prompt.item-limit");
    private static final Pattern DIRECT_ROUTE = rule("prompt.direct-route");
    private static final Pattern CLOCK = rule("prompt.clock");
    private static final Pattern NAMED_FORMAT = rule("prompt.named-format");
    private static final Pattern OUTPUT_LENGTH = rule("prompt.output-length");
    private static final Pattern FORMAT_ONLY = rule("prompt.format-only");


    private static final Pattern CLEAR_REQUEST = rule("prompt.clear-request");
    private static final Pattern COMPLETE_REQUEST = rule("prompt.complete-request");
    private static final Pattern LOOKUP_REQUEST = rule("prompt.lookup-request");
    private static final Pattern UNSPECIFIED_SUBJECT = rule("prompt.unspecified-subject");
    private static final Pattern CODE = rule("prompt.code");
    private static final Pattern NPE = rule("prompt.npe");
    private static final Pattern DRAFT = rule("prompt.draft");
    private static final Pattern LEADING_NOISE = rule("prompt.leading-noise");
    private static final Pattern HEADING = rule("prompt.heading");
    private static final Pattern LINES = rule("prompt.lines");
    private static final Pattern PROTECTED_TOKEN = rule("prompt.protected-token");
    private static final Pattern SUMMARY = rule("prompt.summary");
    private static final Pattern EXPLICIT_COMPARISON = rule("prompt.explicit-comparison");
    private static final Pattern OPTIONS = rule("prompt.options");
    private static final String CONCISE = text("prompt.concise");
    private static final String RANKED_OPTIONS = text("prompt.ranked-options");
    private static final String SUGGESTED_LIMIT = text("prompt.suggested-limit");
    private static final String CODE_DEBUG_FORMAT = text("prompt.code-debug-format");
    private static final int COMPARISON_WITH_CODE_MAX_TOKENS = 640;

    public Result analyze(String original, int maxTokens) {
        return optimize(original, maxTokens, Mode.STRUCTURED);
    }

    public Result compact(String original, int maxTokens) {
        return optimize(original, maxTokens, Mode.COMPACT);
    }

    private Result optimize(String original, int maxTokens, Mode mode) {
        var prepared = clean(protect(original));
        return format(classify(prepared, Integer.MAX_VALUE), maxTokens, mode);
    }

    public ProtectedPrompt protect(String masked) {
        return new ProtectedPrompt(masked, CodeBlockPreservingOptimizer.extract(masked));
    }

    public Prepared clean(ProtectedPrompt input) {
        var separated = input.code();
        var lines = new ArrayList<String>();
        var seen = new LinkedHashSet<String>();
        boolean noiseRemoved = false;
        boolean duplicate = false;
        String markedInput = separated.proseBoundaries();
        var source = rule("review.source").matcher(markedInput);
        String data = "";
        String sourceText = "";
        boolean isolated = false;
        if (source.find() && source.start() > 0) {
            String instruction = markedInput.substring(0, source.start());
            boolean editing = Proofreading.requested(instruction);
            isolated = !editing && !separated.hasCode() && InstructionList.refersToSource(instruction);
            if (isolated || editing) {
                data = markedInput.substring(source.start());
                markedInput = instruction;
                String value = data.substring(source.end() - source.start()).strip();
                if (isolated && !rule("field.empty").matcher(value).matches()) sourceText = value;
            }
        }
        boolean diagnostic = markedInput.lines().anyMatch(DiagnosticLog::isLine)
            && markedInput.lines().anyMatch(line -> !DiagnosticLog.isLine(line)
                && (CODE.matcher(line).find() || rule("evidence.reference").matcher(line).find()));
        var logLines = new ArrayList<String>();
        var boundaries = diagnostic || HEADING.matcher(markedInput).find() ? LINES : SENTENCES;
        for (String raw : boundaries.split(markedInput.strip())) {
            if (diagnostic && DiagnosticLog.isLine(raw)) {
                lines.add(raw);
                logLines.add(raw);
                continue;
            }
            String sentence = raw.strip();
            String cleaned = LEADING_NOISE.matcher(sentence).replaceFirst("");
            if (!preservesLiterals(sentence)) {
                if (!PROTECTED_TOKEN.matcher(sentence).find() && (rule("prompt.small-talk").matcher(cleaned).matches()
                        || rule("prompt.aside").matcher(cleaned).matches())) cleaned = "";
                cleaned = EMOTION.matcher(cleaned).replaceAll("");
                cleaned = IncidentPhrasing.clean(cleaned);
            }
            if (NPE.matcher(sentence).find() && rule("prompt.isolated-error").matcher(cleaned.strip()).matches()) {
                cleaned = text("clean.npe");
            }
            if (COURTESY.matcher(cleaned).matches()) {
                cleaned = "";
            }

            cleaned = LOOKUP_HEDGE.matcher(cleaned).replaceAll(" ");
            cleaned = TELL_HEDGE.matcher(cleaned).replaceFirst(text("clean.tell"));
            cleaned = HEDGE.matcher(cleaned).replaceFirst(text("clean.hedge")).strip();
            noiseRemoved |= !cleaned.equals(sentence);
            if (!cleaned.isBlank()) {
                if (seen.add(cleaned) || PROTECTED_TOKEN.matcher(cleaned).find()) {
                    lines.add(cleaned);
                } else {
                    duplicate = true;
                }
            }
        }
        String instructions = noiseRemoved || duplicate ? String.join("\n", lines) : markedInput;
        String marked = instructions + data;
        String prose = separated.prose(isolated ? instructions : marked).strip();
        if (diagnostic) {
            prose = String.join("\n", prose.lines().filter(line -> !DiagnosticLog.isLine(line)).toList());
        }
        var sentences = SENTENCES.splitAsStream(prose)
            .map(String::strip).filter(sentence -> !sentence.isEmpty())
            .flatMap(sentence -> RequestClauses.split(sentence).stream()).toList();
        var feedback = new ArrayList<Feedback>();
        if (noiseRemoved) {
            feedback.add(new Feedback(BOILERPLATE_REMOVED, text("feedback.pruned")));
        }
        if (duplicate) {
            feedback.add(new Feedback(REDUNDANCY_DETECTED, text("feedback.duplicate")));
        }
        return new Prepared(input, separated.restoreInPlace(marked), prose, sentences, List.copyOf(feedback),
            new DiagnosticLog(List.copyOf(logLines)), sourceText);
    }

    public Classified classify(Prepared prepared, int inputTokens) {
        String prose = prepared.prose();
        boolean hasCode = prepared.input().code().hasCode();
        boolean lookup = lookupIsPrimary(prepared.sentences());
        var diagnostic = EvidenceRequest.extract(prepared);
        var intent = diagnostic.isPresent() ? Intent.ANALYSIS_DEBUG : classifyIntent(prose, hasCode || prepared.log().present(), lookup,
            prepared.sentences().stream().anyMatch(clause -> RequestClauses.explanation(clause).isPresent()));
        var context = ImplementationContext.analyze(prepared);
        boolean implementation = context.requested();
        if (implementation && diagnostic.isEmpty() && intent != Intent.COMPARISON_DECISION) {
            intent = Intent.GENERATION_DRAFT;
        }
        boolean architecture = intent == Intent.GENERATION_DRAFT && PromptDetails.requestsArchitecture(prose)
            && (!implementation || rule("prompt.design").matcher(prose).find());
        var complexity = new TaskComplexityClassifier().classify(prepared.cleanedText(), inputTokens);
        return new Classified(prepared, intent, architecture, context, RequestFocus.inspect(prepared),
            CreationRequest.inspect(prepared.sentences()), InstructionList.parse(prepared), complexity, inputTokens, diagnostic);
    }

    public Result format(Classified classified, int maxTokens) {
        return format(classified, maxTokens, Mode.ADAPTIVE);
    }

    private Result format(Classified classified, int maxTokens, Mode mode) {
        var prepared = classified.prepared();
        String prose = prepared.prose();
        var separated = prepared.input().code();
        var feedback = prepared.feedback();
        var missing = Clarification.essential(classified, maxTokens);
        if (missing.isPresent()) return missing.get();
        if (!prepared.sourceText().isBlank()) {
            var list = classified.instructions();
            if (list.tasks().isEmpty()) return Clarification.unparsed(prepared, maxTokens);
            var notes = new ArrayList<>(feedback);
            notes.add(new Feedback(CONTEXT_REORDERED, "자료 가공 · 요청 작업과 원문 분리"));
            return new Result(list.sourcePrompt(prepared.sourceText()), halfBudget(maxTokens), new Quality(90, 100), notes);
        }
        if (classified.diagnostic().isPresent()) {
            return classified.diagnostic().get().render(prepared, maxTokens);
        }
        if (!separated.hasCode() && !prepared.log().present() && !HEADING.matcher(prose).find()) {
            var review = Proofreading.review(prepared, maxTokens);
            if (review.isPresent()) return review.get();
        }
        var clarification = Clarification.assess(classified, maxTokens);
        if (clarification.isPresent()) {
            return clarification.get();
        }
        if (!HEADING.matcher(prose).find() && !prepared.log().present() && ReadmeAuditRules.matches(prose)) {
            int budget = mode == Mode.ADAPTIVE ? halfBudget(maxTokens) : maxTokens;
            var readme = ReadmeAuditRules.optimize(prose, budget);
            return separated.appendCode(new Result(readme.prompt(), budget, readme.quality(),
                java.util.stream.Stream.concat(feedback.stream(), readme.feedback().stream()).toList()));
        }
        boolean hasHeading = HEADING.matcher(prose).find();
        if (hasHeading || prepared.sentences().isEmpty()) {
            return passthrough(prepared, maxTokens, maxTokens, hasHeading);
        }
        if (!separated.hasCode() && !prepared.log().present()) {
            var directive = ExecutionBrief.extract(prepared);
            if (directive.isPresent()) {
                var brief = directive.get();
                var notes = new ArrayList<>(feedback);
                notes.add(new Feedback(CONTEXT_REORDERED, brief.summary()));
                return new Result(brief.markdown(), halfBudget(maxTokens), new Quality(90, 100), notes);
            }
            var instructions = classified.instructions();
            if (instructions.refined() && !classified.architecture() && !classified.context().requested()
                    && !preservesLiterals(prose) && instructions.tasks().size() == 1 && !hasExplicitFormat(prose)) {
                var refined = InstructionBrief.from(classified);
                if (refined.isPresent()) {
                    var plan = refined.get();
                    var notes = new ArrayList<>(feedback);
                    notes.add(new Feedback(CONTEXT_REORDERED, plan.summary() + " 및 모호한 표현을 작성 기준으로 변환"));
                    return new Result(plan.markdown(), halfBudget(maxTokens), new Quality(90, 100), notes);
                }
            }
            if (instructions.structured() && !classified.architecture() && !classified.context().requested()
                    && !preservesLiterals(prose)) {
                return compose(prepared, maxTokens, "요청 작업과 필수 조건 구분", String.join(" → ", instructions.tasks()), instructions.constraints(),
                    List.of("구성: 요청 순서에 따라 각 결과를 구분하여 제시"));
            }
            if (!classified.architecture() && !classified.context().requested() && !preservesLiterals(prose)) {
                var brief = WritingBrief.extract(prepared);
                if (brief.isPresent()) {
                    var plan = brief.get();
                    return compose(prepared, maxTokens, "문안 작성 · 배경과 출력 조건 구분", plan.goal(), plan.facts(), plan.outputs());
                }
            }
            if (!classified.context().requested() && classified.creation().labeledOnly(prepared.sentences())) {
                return compose(prepared, maxTokens, "결과물 생성 · 목적과 입력 조건 구분", classified.creation().object() + " 생성",
                    classified.creation().fields(), List.of("구성: 요청 조건을 반영한 결과물"));
            }
            var focused = OrderAmountReview.format(prose).or(() -> RedisConnectionReview.format(prose));
            if (focused.isPresent()) {
                var notes = new ArrayList<>(feedback);
                notes.add(new Feedback(CONTEXT_REORDERED, text("feedback.focused")));
                return new Result(focused.get(), halfBudget(maxTokens), new Quality(90, 100), notes);
            }
        }
        var route = Route.parse(prose);
        if (route != null && !separated.hasCode() && !prepared.log().present()) {
            return routePrompt(route, maxTokens, new ArrayList<>(feedback));
        }
        boolean structuredIntent = classified.architecture() || classified.context().requested()
            || prepared.log().present() || EXPLICIT_COMPARISON.matcher(prose).find()
            || PromptDetails.hasNamedComparison(prose);
        if (!separated.hasCode() && !structuredIntent
                && isClearSingleRequest(prepared)) {
            int budget = feedback.isEmpty() ? maxTokens : halfBudget(maxTokens);
            return passthrough(prepared, maxTokens, budget, true);
        }
        if (!separated.hasCode() && preservesLiterals(prose)) {
            return passthrough(prepared, maxTokens, maxTokens, false);
        }
        var result = analyzeProse(classified, maxTokens, mode != Mode.COMPACT);
        if (mode == Mode.ADAPTIVE && result.maxTokens() == maxTokens
                && !OUTPUT_LENGTH.matcher(prose).find()) {
            if (!separated.hasCode() && !prepared.log().present() && classified.inputTokens() <= 25 && !isConcrete(prepared)) {
                boolean explicit = hasExplicitFormat(prose) || hasExplicitDetail(prose) || rule("prompt.intro").matcher(prose).find();
                String wrapper = text("compact.request") + prepared.cleanedText();
                if (!explicit) {
                    wrapper += text("compact.limit") + (SUMMARY.matcher(prose).find() ? text("compact.summary") : text("compact.general"));
                }
                return new Result(wrapper, explicit ? maxTokens : halfBudget(maxTokens), result.quality(), result.feedback());
            }
            if (result.prompt().startsWith(Slot.GOAL.heading) && !hasExplicitDetail(prose)) {
                result = new Result(result.prompt(), halfBudget(maxTokens), result.quality(), result.feedback());
            }
        }
        return separated.appendCode(result);
    }

    private static Result compose(Prepared prepared, int maxTokens, String summary, String goal, List<String> conditions, List<String> format) {
        var slots = new EnumMap<Slot, List<String>>(Slot.class);
        slots.put(Slot.GOAL, List.of(text("label.goal") + goal));
        slots.put(Slot.CONSTRAINT, conditions.isEmpty() ? List.of(CONCISE) :
            conditions.stream().map(line -> line.startsWith("원문: ") ? line : NounPhraseNormalizer.finish(line)).distinct().toList());
        slots.put(Slot.FORMAT, format);
        if (slots.values().stream().flatMap(List::stream).anyMatch(NounPhraseNormalizer::unresolved)) {
            return Clarification.unparsed(prepared, maxTokens);
        }
        var notes = new ArrayList<>(prepared.feedback());
        notes.add(new Feedback(CONTEXT_REORDERED, summary));
        return new Result(render(slots, true), halfBudget(maxTokens), new Quality(90, 100), notes);
    }

    private static int halfBudget(int maxTokens) {
        return Math.min(maxTokens, Math.max(300, maxTokens / 2));
    }

    private static Result passthrough(Prepared prepared, int originalMax, int budget, boolean clear) {
        var feedback = new ArrayList<>(prepared.feedback());
        if (clear) {
            feedback.add(new Feedback(ALREADY_OPTIMIZED, text("feedback.clear")));
        }
        return new Result(prepared.cleanedText(), budget, new Quality(originalMax == budget ? 100 : 90, 100), feedback);
    }

    private static boolean isClearSingleRequest(Prepared prepared) {
        String text = prepared.prose();
        if (prepared.sentences().size() != 1 || text.chars().filter(ch -> ch == '.' || ch == '?').limit(2).count() > 1
                || BROAD.matcher(text).matches() || VAGUE.matcher(text).find()) {
            return false;
        }
        var request = CLEAR_REQUEST.matcher(text);
        if (!request.matches()) {
            request = COMPLETE_REQUEST.matcher(text);
            if (!request.matches()) {
                return isConcrete(prepared);
            }
        }
        String subject = request.group("subject").strip();
        return subject.length() >= 2 && !UNSPECIFIED_SUBJECT.matcher(subject).matches();
    }

    private static boolean isConcrete(Prepared prepared) {
        String text = prepared.prose();
        String comparable = PROTECTED_TOKEN.matcher(text).replaceAll(text("clean.identifier"));
        return prepared.sentences().size() == 1 && comparable.codePointCount(0, comparable.length()) <= 60
            && !BROAD.matcher(text).matches()
            && !hasExplicitFormat(text) && !PromptDetails.hasTechnicalDetails(text)
            && (CLEAR_REQUEST.matcher(text).matches()
                || rule("check.action-tail").matcher(text).find() && !requestNeedsStructure(text));
    }

    private static boolean requestNeedsStructure(String text) {
        return CODE.matcher(text).find() || DRAFT.matcher(text).find()
            || EXPLICIT_COMPARISON.matcher(text).find() || OPTIONS.matcher(text).find();
    }

    private static boolean lookupIsPrimary(List<String> sentences) {
        return sentences.stream().filter(sentence -> !FORMAT_ONLY.matcher(sentence).matches()
            && !VAGUE.matcher(sentence).find()).reduce((first, last) -> last)
            .filter(sentence -> LOOKUP_REQUEST.matcher(sentence).find()).isPresent();
    }
    private static boolean hasExplicitFormat(String text) {
        return NAMED_FORMAT.matcher(text).find() || OUTPUT_LENGTH.matcher(text).find();
    }

    private static boolean preservesLiterals(String original) {
        return original.indexOf(96) >= 0 || original.contains("\"") || original.contains("“") || original.contains("‘");
    }

    private Result analyzeProse(Classified classified, int maxTokens, boolean enrich) {
        var prepared = classified.prepared();
        String prose = prepared.prose();
        boolean hasCode = prepared.input().code().hasCode();
        var feedback = new ArrayList<>(prepared.feedback());
        var unique = prepared.sentences();
        boolean courtesyRemoved = feedback.stream().anyMatch(item -> item.type() == BOILERPLATE_REMOVED);
        boolean duplicate = feedback.stream().anyMatch(item -> item.type() == REDUNDANCY_DETECTED);
        var log = prepared.log();
        if (log.present() && log.evidence().size() < log.lines().size()) {
            feedback.add(new Feedback(REDUNDANCY_DETECTED, "반복 로그와 정보성 메시지 축약"));
        }
        boolean vague = unique.stream().anyMatch(sentence -> VAGUE.matcher(sentence).find());
        if (vague) {
            feedback.add(new Feedback(MISSING_CONSTRAINTS, text("feedback.length")));
        }

        boolean shortLimit = unique.stream().anyMatch(sentence -> SHORT_LIMIT.matcher(sentence).find());
        boolean lengthSuggestion = shortLimit
            && unique.stream().noneMatch(PromptRules::hasConflictingLimit);
        var contentSentences = shortLimit ? unique.stream().filter(sentence -> !isStandaloneLengthHint(sentence))
            .map(sentence -> SHORT_LIMIT.matcher(sentence).replaceAll("").strip())
            .filter(sentence -> !sentence.isBlank()).toList() : unique;
        var slots = new EnumMap<Slot, List<String>>(Slot.class);
        for (var slot : Slot.values()) {
            slots.put(slot, new ArrayList<>());
        }

        var formats = new LinkedHashSet<String>();
        var lengths = new LinkedHashSet<String>();
        boolean implementation = classified.intent() == Intent.GENERATION_DRAFT && !classified.architecture()
            && classified.context().requested();
        var requirements = new ArrayList<String>();
        for (String sentence : contentSentences) {
            if (implementation && !FORMAT_ONLY.matcher(sentence).matches()) {
                requirements.add(sentence);
                // A data format in the task itself is not necessarily the response format.
                if (!rule("task.response").matcher(sentence).find()) continue;
            } else if (!implementation) {
                requirements.add(sentence);
            }
            var example = RequestClauses.example(sentence);
            if (example.isPresent()) {
                formats.add(example.get());
                continue;
            }
            if (!FORMAT_ONLY.matcher(sentence).matches() && !log.isGenericQuestion(sentence)) {
                slots.get(classify(sentence)).add(sentence);
            }
            var format = NAMED_FORMAT.matcher(sentence);
            while (format.find()) {
                formats.add(text("label.format") + (format.group("name") == null ? format.group("literal") : format.group("name")));
            }
            OUTPUT_LENGTH.matcher(sentence).results().forEach(limit -> lengths.add(text("label.length") + limit.group().strip()));
        }
        slots.get(Slot.FORMAT).addAll(formats);

        String cleaned = String.join("\n", unique);
        boolean explicitFormat = !formats.isEmpty();
        boolean architectureRequest = classified.architecture();
        boolean suggestions = !implementation && !architectureRequest && classified.focus().requestsSuggestions();
        var intent = classified.intent();
        var explanation = contentSentences.stream().map(RequestClauses::explanation)
            .flatMap(java.util.Optional::stream).findFirst();
        String defaultFormat = null;
        if (!explicitFormat && (enrich || architectureRequest || hasCode || log.present())) {
            defaultFormat = intent.format;
            if (architectureRequest) {
                defaultFormat = PromptDetails.ARCHITECTURE_FORMAT;
            } else if (implementation) {
                defaultFormat = text("format.implementation");
            } else if (suggestions) {
                defaultFormat = text("format.outcome");
            } else if (intent == Intent.COMPARISON_DECISION && PromptDetails.hasNamedComparison(cleaned)) {
                defaultFormat = text("format.comparison");
            } else if (log.present()) {
                defaultFormat = text("format.logs");
            } else if (PromptDetails.misreportedCost(cleaned)) {
                defaultFormat = text("format.cost");
            } else if (hasCode && intent == Intent.ANALYSIS_DEBUG) {
                defaultFormat = CODE_DEBUG_FORMAT;
            } else if (explanation.isPresent()) {
                defaultFormat = text("format.explanation");
            }
            if (intent == Intent.SUMMARY_EXTRACT && (lengthSuggestion || !lengths.isEmpty())) {
                defaultFormat = text("format.summary-limited");
            }
        }
        boolean structured = unique.size() > 1 || lengthSuggestion || defaultFormat != null || explicitFormat
            || PromptDetails.hasTechnicalDetails(cleaned);
        boolean compareWithCode = false;
        if (structured) {
            var goals = List.copyOf(slots.get(Slot.GOAL));
            var audience = goals.stream().filter(goal -> AUDIENCE.matcher(goal).find()).toList();
            var objectives = goals.stream().filter(goal -> !audience.contains(goal)).toList();
            var details = implementation ? classified.context().details(requirements)
                : suggestions ? classified.focus().details(requirements)
                : PromptDetails.extract(String.join("\n", requirements), objectives, requirements, intent.title,
                    architectureRequest, prepared.input().code().blocks());
            var conditions = slots.get(Slot.CONSTRAINT);
            conditions.removeIf(condition -> details.represented().contains(condition) || details.constraints().stream()
                .anyMatch(extracted -> extracted.endsWith(": " + condition)));
            conditions.replaceAll(PromptDetails::requirement);
            conditions.addAll(0, details.constraints());
            if (log.present()) {
                conditions.add(text("label.logs") + String.join("\n  ", log.evidence()));
            }
            conditions.addAll(lengths);
            if (lengthSuggestion) {
                conditions.add(SUGGESTED_LIMIT);
            }
            slots.get(Slot.GOAL).clear();
            String purpose = log.present() && (objectives.isEmpty() || details.purpose().equals(intent.title))
                ? log.subject() + " " + intent.title : details.purpose();
            slots.get(Slot.GOAL).add(details.compareWithCode() ? purpose : text("label.goal") + purpose);
            audience.stream().filter(goal -> !details.represented().contains(goal))
                .map(PromptDetails::requirement).map(topic -> rule("prompt.audience-prefix").matcher(topic).replaceFirst(""))
                .filter(topic -> !topic.isBlank()).distinct().forEach(topic -> slots.get(Slot.GOAL).add(text("label.audience") + topic));
            for (String goal : objectives) {
                String topic = PromptDetails.requirement(goal);
                String subject = rule("prompt.cause-ending").matcher(topic).replaceFirst("").strip();
                if (details.represented().contains(goal) || topic.isBlank()
                        || conditions.stream().anyMatch(condition -> condition.endsWith(topic))) {
                    continue;
                }
                if (!intent.title.startsWith(rule("task.object").matcher(subject).replaceFirst("") + " ")
                        && !details.purpose().contains(subject)) {
                    conditions.add(text("label.consideration") + topic);
                }
            }
            boolean concise = !hasExplicitDetail(cleaned);
            if (explanation.filter(RequestClauses.Explanation::simple).isPresent()) {
                conditions.add(text("label.scope") + (concise ? text("scope.no-intro") : "") + text("scope.simple"));
            } else if (concise) {
                conditions.add(details.compareWithCode() ? text("scope.debug-code") : CONCISE);
            }
            String context = timeContext(cleaned);
            if (context != null && rule("route.context").matcher(cleaned).find()) {
                conditions.add(context);
            }
            if (details.compareWithCode() && !explicitFormat) {
                slots.get(Slot.FORMAT).add(text("format.compare-code").formatted(details.alternatives()));
                compareWithCode = concise;
            } else if (defaultFormat != null) {
                slots.get(Slot.FORMAT).add(defaultFormat);
            }
            var representedContents = new LinkedHashSet<String>();
            slots.get(Slot.GOAL).stream().map(PromptDetails::contentKey).forEach(representedContents::add);
            conditions.removeIf(String::isBlank);
            conditions.removeIf(condition -> !representedContents.add(PromptDetails.contentKey(condition)));
            // Validate each natural-language slot before merging. Never rewrite a log or a code block.
            if (slots.values().stream().flatMap(List::stream).anyMatch(NounPhraseNormalizer::unresolved)) {
                if (!hasCode && !log.present() && !implementation && !classified.architecture()) {
                    var recovery = InstructionBrief.from(classified);
                    if (recovery.isPresent()) {
                        var brief = recovery.get();
                        feedback.add(new Feedback(CONTEXT_REORDERED, brief.summary()));
                        return new Result(brief.markdown(), halfBudget(maxTokens), new Quality(90, 100), feedback);
                    }
                }
                return Clarification.unparsed(prepared, maxTokens);
            }
            mergeRelatedConditions(conditions);
        }
        String optimized = structured ? render(slots, enrich) : cleaned;
        if (!optimized.equals(cleaned)) {
            String evidence = implementation ? classified.context().evidence() : "";
            feedback.add(new Feedback(CONTEXT_REORDERED, evidence.isEmpty() ? (classified.architecture() ? "설계" : intent.title) + " · " + text("feedback.structured")
                : text("feedback.evidence").formatted(evidence)));
        }

        boolean unresolved = contentSentences.stream().anyMatch(sentence -> VAGUE.matcher(sentence).find());
        int optimizedMax = maxTokens;
        if (!unresolved) {
            int itemLimit = lengthSuggestion ? 10 : explicitLimit(unique);
            if (itemLimit > 0) {
                optimizedMax = Math.min(maxTokens, Math.max(256, itemLimit * 80));
            } else if (compareWithCode && unique.stream().noneMatch(PromptRules::hasConflictingLimit)) {
                // Leave room for the comparison and code example in the three-part format.
                optimizedMax = Math.min(maxTokens, COMPARISON_WITH_CODE_MAX_TOKENS);
            }
        }
        int ambiguityPenalty = vague ? 15 : 0;
        int before = 100 - ambiguityPenalty - (courtesyRemoved ? 10 : 0) - (duplicate ? 10 : 0);
        int after = 100 - (unresolved && vague ? 15 : 0);
        return new Result(optimized, optimizedMax, new Quality(before, after), feedback);
    }

    private record Route(String origin, String destination, String time, String period) {
        static Route parse(String prose) {
            var direct = DIRECT_ROUTE.matcher(prose);
            if (direct.matches()) return new Route(direct.group("origin"), direct.group("destination"), "", "");
            var objective = rule("route.objective").matcher(prose);
            if (!objective.find()) return null;
            var origin = rule("route.origin").matcher(prose);
            var destination = rule("route.destination").matcher(prose);
            if (!origin.find() || !destination.find()) return null;
            String remaining = prose;
            for (var part : List.of(origin, destination, objective)) {
                remaining = part.pattern().matcher(remaining).replaceFirst(" ");
            }
            var clock = CLOCK.matcher(remaining);
            String time = clock.find() ? clock.group() : "";
            var departure = rule("route.departure").matcher(clock.replaceFirst(""));
            String period = departure.find() ? departure.group("period") : "";
            // Unparsed restrictions must remain available to the general formatter.
            if (!rule("route.separator").matcher(departure.replaceFirst("")).matches()) return null;
            return new Route(origin.group(1), destination.group(1), time, period);
        }
    }

    private static Result routePrompt(Route route, int maxTokens, List<Feedback> feedback) {
        var constraints = new ArrayList<String>();
        String time = route.time();
        if (!time.isEmpty() || !route.period().isEmpty()) {
            String period = rule("route.period").matcher(route.period()).matches()
                ? route.period() + text("route.after") : "";
            String value = normalizedTime(time).isEmpty() ? time : normalizedTime(time) + " (" + time + ")";
            constraints.add(text("route.time") + (value + " " + period).strip());
            String traffic = timeContext(time + route.period());
            if (traffic != null) constraints.add(traffic);
        }
        constraints.add(CONCISE);
        var slots = new EnumMap<Slot, List<String>>(Slot.class);
        slots.put(Slot.GOAL, List.of(text("route.goal"), text("route.from") + route.origin().strip(), text("route.to") + route.destination().strip()));
        slots.put(Slot.CONSTRAINT, constraints);
        slots.put(Slot.FORMAT, List.of(RANKED_OPTIONS));
        String optimized = render(slots, true);
        feedback.add(new Feedback(CONTEXT_REORDERED, text("feedback.route")));
        return new Result(optimized, maxTokens, new Quality(90, 100), feedback);
    }

    private static void mergeRelatedConditions(List<String> conditions) {
        for (var label : List.of(text("label.symptom"), text("label.consideration"))) {
            var values = conditions.stream().filter(line -> line.startsWith(label))
                .map(line -> line.substring(label.length())).toList();
            if (values.size() > 1) {
                int first = conditions.indexOf(label + values.getFirst());
                conditions.removeIf(line -> line.startsWith(label));
                conditions.add(first, label + String.join(" · ", values));
            }
        }
    }

    private static Intent classifyIntent(String text, boolean hasCode, boolean lookup, boolean explain) {
        if (hasCode || CODE.matcher(text).find() || PromptDetails.misreportedCost(text)
                || RedisConnectionReview.matches(text) || OrderAmountReview.matches(text)) {
            return Intent.ANALYSIS_DEBUG;
        }
        if (EXPLICIT_COMPARISON.matcher(text).find() || PromptDetails.hasNamedComparison(text)) {
            return Intent.COMPARISON_DECISION;
        }
        if (explain) {
            return Intent.ANALYSIS_DEBUG;
        }
        if (!lookup && (DRAFT.matcher(text).find() || PromptDetails.requestsArchitecture(text))) {
            return Intent.GENERATION_DRAFT;
        }
        if (SUMMARY.matcher(text).find()) {
            return Intent.SUMMARY_EXTRACT;
        }
        if (OPTIONS.matcher(text).find()) {
            return Intent.COMPARISON_DECISION;
        }
        return hasCode ? Intent.ANALYSIS_DEBUG : Intent.GENERATION_DRAFT;
    }

    public enum Intent {
        ANALYSIS_DEBUG(text("intent.debug"), text("format.debug")),
        COMPARISON_DECISION(text("intent.decision"), text("format.decision")),
        SUMMARY_EXTRACT(text("intent.summary"), text("format.summary")),
        GENERATION_DRAFT(text("intent.draft"), text("format.draft"));

        private final String title;
        private final String format;

        Intent(String title, String format) {
            this.title = title;
            this.format = format;
        }
    }

    private static boolean hasExplicitDetail(String text) {
        return rule("prompt.detail").matcher(text).find();
    }

    private static String timeContext(String text) {
        String time = normalizedTime(text);
        String clock = time.isEmpty() ? "" : " (" + time + ")";
        var period = rule("route.period").matcher(text);
        if (period.find()) return text("route.traffic").formatted(period.group(), clock);
        return time.isEmpty() ? null : text("route.at-time").formatted(time);
    }

    private static String normalizedTime(String text) {
        var clock = CLOCK.matcher(text);
        if (!clock.find()) {
            return "";
        }
        int hour = Integer.parseInt(clock.group(2));
        int minute = clock.group(3) == null ? 0 : Integer.parseInt(clock.group(3));
        if (hour < 1 || hour > 12 || minute > 59) {
            return "";
        }
        return LocalTime.of(hour % 12 + (clock.group(1).equals(text("route.pm")) ? 12 : 0), minute).toString();
    }

    private static boolean isStandaloneLengthHint(String sentence) {
        return SHORT_LIMIT.matcher(sentence).lookingAt()
            && rule("prompt.standalone-limit").matcher(sentence).matches();
    }

    private static boolean hasConflictingLimit(String sentence) {
        return ITEM_LIMIT.matcher(sentence).find() || hasExplicitDetail(sentence)
            || rule("prompt.conflict-limit").matcher(sentence).matches();
    }

    private static Slot classify(String sentence) {
        if (AUDIENCE.matcher(sentence).find()) {
            return Slot.GOAL;
        }
        if (rule("prompt.checklist").matcher(sentence).find() && !hasExplicitFormat(sentence)) {
            return Slot.GOAL;
        }
        if (CONSTRAINT.matcher(sentence).find() && !ITEM_LIMIT.matcher(sentence).find()) {
            return Slot.CONSTRAINT;
        }
        return Slot.GOAL;
    }

    private static int explicitLimit(List<String> sentences) {
        var counts = new LinkedHashSet<Integer>();
        for (var sentence : sentences) {
            var matcher = ITEM_LIMIT.matcher(sentence);
            while (matcher.find()) {
                counts.add(Integer.parseInt(matcher.group(1)));
            }
        }
        return counts.size() == 1 ? counts.getFirst() : 0;
    }

    private static String render(EnumMap<Slot, List<String>> slots, boolean enrich) {
        var output = new StringBuilder();
        for (var slot : Slot.values()) {
            if (!output.isEmpty()) {
                output.append("\n\n");
            }
            output.append(slot.heading);
            if (slot == Slot.CONSTRAINT) output.append(text("heading.required"));
            for (String sentence : slots.get(slot)) {
                String label = switch (slot) {
                    case GOAL -> "";
                    case CONSTRAINT -> text("label.constraint");
                    case FORMAT -> text("label.default-format");
                };
                output.append("\n- ").append(!enrich || label.isEmpty() || sentence.startsWith("1)")
                        || sentence.equals(text("scope.debug-code")) || rule("prompt.label-prefix").matcher(sentence).matches()
                        ? "" : label + ": ")
                    .append(sentence);
            }
        }
        return output.toString();
    }

    private enum Mode { STRUCTURED, COMPACT, ADAPTIVE }

    private enum Slot {
        GOAL(text("heading.goal")),
        CONSTRAINT(text("heading.constraints")),
        FORMAT(text("heading.format"));

        private final String heading;

        Slot(String heading) {
            this.heading = heading;
        }
    }

    public record ProtectedPrompt(String protectedText, CodeBlockPreservingOptimizer.SeparatedPrompt code) {}

    public record Prepared(ProtectedPrompt input, String cleanedText, String prose, List<String> sentences,
                           List<Feedback> feedback, DiagnosticLog log, String sourceText) {}

    public record Classified(Prepared prepared, Intent intent, boolean architecture, ImplementationContext context,
                             RequestFocus focus, CreationRequest creation, InstructionList instructions,
                             TaskComplexity complexity, int inputTokens, java.util.Optional<EvidenceRequest> diagnostic) {}
    public record Result(String prompt, int maxTokens, Quality quality, List<Feedback> feedback) {
        public Result {
            feedback = List.copyOf(feedback);
        }
    }
}

