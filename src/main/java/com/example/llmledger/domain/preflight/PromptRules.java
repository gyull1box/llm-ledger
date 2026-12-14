package com.example.llmledger.domain.preflight;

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
    private static final Pattern SENTENCES = Pattern.compile("(?<=[.!?。！？])\\s+|\\R+");
    private static final String GREETING = "안녕하세요|감사합니다|고맙습니다|오늘도\\s*고생이\\s*많으십니다|수고하십니다";
    private static final Pattern COURTESY = Pattern.compile("^\\s*(?:" + GREETING + ")[\\s.!?。！？,]*$", Pattern.MULTILINE);
    private static final Pattern EMOTION = Pattern.compile("아\\s*진짜\\s*(?:미치겠네|왜\\s*이러지)[^?.!。！？<_]*[?.!。！？]?"
        + "|너무\\s*급해서\\s*그런데요[,!.]?|집에\\s*가고\\s*싶다[.]*|빨리\\s*가고\\s*싶다[.]*", Pattern.MULTILINE);
    private static final Pattern HEDGE = Pattern.compile("(?:해\\s*주실\\s*수\\s*있을까요|해\\s*줄\\s*수\\s*있을까(?:요)?"
        + "|해\\s*주시면\\s*감사하겠습니다|(?<space>\\s+)부탁드릴게요)[?!.。！？]*$");
    private static final Pattern LOOKUP_HEDGE = Pattern.compile("\\s*좀(?:\\s*빨리)?\\s+(?=(?:조회|검색|확인)해)");
    private static final Pattern TELL_HEDGE = Pattern.compile("좀\\s+알려\\s*주세요[.!?。！？]*$");
    private static final Pattern VAGUE = Pattern.compile("너무\\s*길지\\s*않게|적당히|알아서|자세히|대충");
    private static final Pattern SHORT_LIMIT = Pattern.compile("너무\\s*길지\\s*않게");
    private static final Pattern BROAD = Pattern.compile("^(?:정리|요약|설명)(?:\\s*좀)?\\s*해\\s*줘[.!?]*$|.+(?:한|할)\\s*거\\s*해\\s*줘[.!?]*$");
    private static final Pattern CONSTRAINT = Pattern.compile("반드시|필수|꼭|영업일|제외|이내|제한|금지|이하|이상|충돌|겹치|정합성|신경|길이|분량");
    private static final Pattern AUDIENCE = Pattern.compile("읽을|볼\\s*거|볼거|대상|독자");
    private static final Pattern ITEM_LIMIT = Pattern.compile("(\\d{1,3})\\s*(?:개\\s*)?항목\\s*(?:이내|이하)");
    private static final Pattern FAST_ROUTE = Pattern.compile(
        "^(?:(?:집에\\s*가고\\s*싶다|빨리\\s*가고\\s*싶다)[.!]\\s*)*"
            + "(?<time>(?:오전|오후)\\s*\\d{1,2}시(?:\\s*\\d{1,2}분)?)\\s*(?:에\\s*)?퇴근(?:인데|하고)\\s*"
            + "(?:여긴|여기는|현재\\s*위치는)\\s*(?<origin>[^.!?\\r\\n]{1,80}?)(?:이고|이고요)[,\\s]*"
            + "(?:집은|도착지는)\\s*(?<destination>[^.!?\\r\\n]{1,80}?)(?:임|이야|입니다)[.,\\s]*"
            + "(?:어떻게\\s*해야\\s*)?가장\\s*빨리\\s*갈\\s*수\\s*있(?:나|을까|나요)[.!?]?$");
    private static final Pattern DIRECT_ROUTE = Pattern.compile(
        "^(?<origin>[^.!?\\r\\n]{1,80}?)에서\\s*(?<destination>[^.!?\\r\\n]{1,80}?)까지\\s*"
            + "(?:가는\\s*)?(?:가장\\s*)?빠른\\s*(?:이동\\s*)?경로(?:를)?\\s*(?:추천|알려)\\s*(?:해\\s*줘|줘)[.!?]?$");
    private static final Pattern CLOCK = Pattern.compile("(오전|오후)\\s*(\\d{1,2})시(?:\\s*(\\d{1,2})분)?");
    private static final Pattern NAMED_FORMAT = Pattern.compile(
        "(?<![가-힣])(?<name>표|테이블|리스트|불릿|목록|코드)(?=으?로|만|\\s*(?:형식|블록|형태|[.!?。！？]|$))"
            + "|(?<![A-Za-z0-9_])(?<literal>JSON|CSV|마크다운)(?![A-Za-z0-9_])", Pattern.CASE_INSENSITIVE);
    private static final Pattern OUTPUT_LENGTH = Pattern.compile(
        "(?:최대\\s*)?\\d{1,4}\\s*(?:개\\s*항목|항목|줄|문장|자|개|토큰)\\s*(?:이내|이하|미만)");
    private static final Pattern FORMAT_ONLY = Pattern.compile(
        "(?:표|테이블|리스트|불릿|목록|코드|JSON|CSV|마크다운)(?:\\s*형식)?(?:으?로|만)\\s*"
            + "(?:정리|요약|출력|작성|제공|응답)해\\s*(?:줘(?:요)?|주세요)[.!?。！？]*$", Pattern.CASE_INSENSITIVE);
    private static final String LOOKUP_VERB = "(?:검색|조회|확인)해|찾아";
    private static final String REQUEST_POLITENESS = "\\s*(?:줘(?:요)?|주세요|주실래요)[.!?。！？]*";
    private static final Pattern CLEAR_REQUEST = Pattern.compile(
        "(?<subject>.+?)\\s*(?:(?:요약|정리|번역|설명|계산)해|" + LOOKUP_VERB + ")" + REQUEST_POLITENESS + "$");
    private static final Pattern COMPLETE_REQUEST = Pattern.compile(
        "(?<subject>.+?)\\s*(?:(?:설계|구현|작성|분석|비교|추천|검토|점검|평가)"
            + "(?:해" + REQUEST_POLITENESS + "|하(?:세요|십시오)[.!?。！？]*)|(?:알려|써)" + REQUEST_POLITENESS + ")$");
    private static final Pattern LOOKUP_REQUEST = Pattern.compile("(?:(?:" + LOOKUP_VERB + "|요약해|정리해)"
        + REQUEST_POLITENESS + "|(?:조회|검색|확인|요약)\\s*(?:부탁(?:합니다|드립니다|해)?|요청(?:합니다)?)?[.!?。！？]*)$");
    private static final Pattern UNSPECIFIED_SUBJECT = Pattern.compile(
        "(?:(?:이|그|저)\\s*|(?:위|아래)(?:의)?\\s*)?(?:내용|자료|문서|텍스트|이것|이거|그것|그거)[을를]?");
    private static final Pattern CODE = Pattern.compile("해결\\s*코드|에러|오류|원인|버그|안\\s*돼요|동일 증상 지속|트러블슈팅|중복\\s*실행|리뷰|이슈|왜|\\b(?:NPE|NullPointerException|pinning)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern NPE = Pattern.compile("\\b(?:NPE|NullPointerException)\\b");
    private static final Pattern DRAFT = Pattern.compile("초안|문자|메일|공지|안내문|작성|기획|만들어\\s*줘");
    private static final Pattern LEADING_NOISE = Pattern.compile(
        "^(?:(?:" + GREETING + "|너무\\s*급해서(?:요|\\s*그런데요)|아\\s*진짜\\s*왜\\s*이러지|아\\s*그리고"
            + "|집에\\s*가고\\s*싶다|빨리\\s*가고\\s*싶다|허리가\\s*좀\\s*아파서요)[\\s.!?。！？,]+"
            + "|아\\s*진짜\\s*미치겠네[^?.!。！？<_]*(?:[?.!。！？]|$)\\s*)+");
    private static final Pattern STANDALONE_NOISE_CLAUSE = Pattern.compile("(?<=\\s)허리가\\s*좀\\s*아파서요[.!?。！？]*$");
    private static final Pattern HEADING = Pattern.compile("(?m)^\\h*###(?:\\h+|(?=\\p{L}))\\S");
    private static final Pattern LINES = Pattern.compile("\\R+");
    private static final Pattern PROTECTED_TOKEN = Pattern.compile("<[A-Z_]+_[0-9]+>");
    private static final Pattern SUMMARY = Pattern.compile("요약|정리|핵심|체크리스트|리스트|검색|조회|찾아|확인");
    private static final Pattern EXPLICIT_COMPARISON = Pattern.compile("비교|장단점|차이|중에|어떤\\s*게|빠른\\s*길|\\bvs\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern OPTIONS = Pattern.compile("경로|빠른|비교|추천|선택|장단점");
    private static final String CONCISE = "답변 범위: 불필요한 서론 없이 핵심 결론만 간결하게 제시";
    private static final String RANKED_OPTIONS =
        "구성: 우선순위별 핵심 요약 리스트 (최대 3개 안, 항목별 예상 소요 시간/비용 및 핵심 근거 포함)";
    private static final String SUGGESTED_LIMIT = "분량 제한: 핵심 항목 10개 이내로 간결하게 요약";
    private static final String CODE_DEBUG_FORMAT = "구성: 발생 원인 요약 → 근거 코드 → 수정 코드";
    private static final int CONCISE_REFUND_GUIDE_MAX_TOKENS = 640;

    public Result analyze(String original, int maxTokens) {
        return optimize(original, maxTokens, Mode.STRUCTURED, Integer.MAX_VALUE);
    }

    public Result compact(String original, int maxTokens) {
        return optimize(original, maxTokens, Mode.COMPACT, Integer.MAX_VALUE);
    }

    public Result adaptive(String original, int maxTokens, int inputTokens) {
        return optimize(original, maxTokens, Mode.ADAPTIVE, inputTokens);
    }

    private Result optimize(String original, int maxTokens, Mode mode, int inputTokens) {
        var prepared = clean(protect(original));
        return format(classify(prepared, inputTokens), maxTokens, mode);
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
        boolean diagnostic = markedInput.lines().anyMatch(DiagnosticLog::isLine)
            && markedInput.lines().anyMatch(line -> !DiagnosticLog.isLine(line) && CODE.matcher(line).find());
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
                cleaned = EMOTION.matcher(cleaned).replaceAll("");
                cleaned = IncidentPhrasing.clean(cleaned);
            }
            if (cleaned.isBlank() && NPE.matcher(sentence).find()) {
                cleaned = "NPE 발생.";
            }
            if (COURTESY.matcher(cleaned).matches()) {
                cleaned = "";
            }
            cleaned = STANDALONE_NOISE_CLAUSE.matcher(cleaned).replaceFirst("");
            cleaned = LOOKUP_HEDGE.matcher(cleaned).replaceAll(" ");
            cleaned = TELL_HEDGE.matcher(cleaned).replaceFirst("알려줘");
            cleaned = HEDGE.matcher(cleaned).replaceFirst("${space}해줘.").strip();
            noiseRemoved |= !cleaned.equals(sentence);
            if (!cleaned.isBlank()) {
                if (seen.add(cleaned) || PROTECTED_TOKEN.matcher(cleaned).find()) {
                    lines.add(cleaned);
                } else {
                    duplicate = true;
                }
            }
        }
        String marked = noiseRemoved || duplicate ? String.join("\n", lines) : markedInput;
        String prose = separated.prose(marked).strip();
        if (diagnostic) {
            prose = String.join("\n", prose.lines().filter(line -> !DiagnosticLog.isLine(line)).toList());
        }
        var sentences = SENTENCES.splitAsStream(prose)
            .map(String::strip).filter(sentence -> !sentence.isEmpty())
            .flatMap(sentence -> RequestClauses.split(sentence).stream()).toList();
        var feedback = new ArrayList<Feedback>();
        if (noiseRemoved) {
            feedback.add(new Feedback(BOILERPLATE_REMOVED, "인사말, 감정어 또는 완곡 표현을 정리했습니다."));
        }
        if (duplicate) {
            feedback.add(new Feedback(REDUNDANCY_DETECTED, "반복된 문장을 한 번만 남겼습니다."));
        }
        return new Prepared(input, separated.restoreInPlace(marked), prose, sentences, List.copyOf(feedback),
            new DiagnosticLog(List.copyOf(logLines)));
    }

    public Classified classify(Prepared prepared, int inputTokens) {
        String prose = prepared.prose();
        boolean hasCode = prepared.input().code().hasCode();
        boolean lookup = lookupIsPrimary(prepared.sentences());
        var intent = classifyIntent(prose, hasCode || prepared.log().present(), lookup,
            prepared.sentences().stream().anyMatch(clause -> RequestClauses.explanation(clause).isPresent()));
        boolean implementation = !hasCode && !prepared.log().present() && Clarification.requestsImplementation(prepared);
        if (implementation && (intent == Intent.SUMMARY_EXTRACT
                || prepared.sentences().stream().anyMatch(Clarification::isGuideField))) {
            intent = Intent.GENERATION_DRAFT;
        }
        boolean architecture = intent == Intent.GENERATION_DRAFT && PromptDetails.requestsArchitecture(prose)
            && (!implementation || prose.matches("(?s).*(?:아키텍처|패턴|설계).*"));
        var complexity = new TaskComplexityClassifier().classify(prepared.cleanedText(), inputTokens);
        return new Classified(prepared, intent, architecture, implementation, complexity, inputTokens);
    }

    public Result format(Classified classified, int maxTokens) {
        return format(classified, maxTokens, Mode.ADAPTIVE);
    }

    private Result format(Classified classified, int maxTokens, Mode mode) {
        var prepared = classified.prepared();
        String prose = prepared.prose();
        var separated = prepared.input().code();
        var feedback = prepared.feedback();
        var clarification = Clarification.assess(classified, maxTokens);
        if (clarification.isPresent()) {
            return clarification.get();
        }
        if (ReadmeAuditRules.isStructured(prose)) {
            return new Result(prepared.cleanedText(), maxTokens, new Quality(100, 100), feedback);
        }
        if (!prepared.log().present() && ReadmeAuditRules.matches(prose)) {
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
            var focused = OrderAmountReview.format(prose).or(() -> RedisConnectionReview.format(prose));
            if (focused.isPresent()) {
                var notes = new ArrayList<>(feedback);
                notes.add(new Feedback(CONTEXT_REORDERED, "검토에 필요한 입력값과 요청을 구분했습니다."));
                return new Result(focused.get(), halfBudget(maxTokens), new Quality(90, 100), notes);
            }
        }
        boolean structuredIntent = classified.architecture() || classified.implementation()
            || prepared.log().present() || EXPLICIT_COMPARISON.matcher(prose).find()
            || PromptDetails.hasNamedComparison(prose);
        if (!separated.hasCode() && !structuredIntent && !FAST_ROUTE.matcher(prose).matches() && !DIRECT_ROUTE.matcher(prose).matches()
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
                boolean explicit = hasExplicitFormat(prose) || hasExplicitDetail(prose) || prose.contains("서론");
                String wrapper = "[요청] " + prepared.cleanedText();
                if (!explicit) {
                    wrapper += "\n[제약] " + (SUMMARY.matcher(prose).find() ? "서론 제외, 핵심 5개 이내" : "서론 제외, 핵심만");
                }
                return new Result(wrapper, explicit ? maxTokens : halfBudget(maxTokens), result.quality(), result.feedback());
            }
            if (result.prompt().startsWith(Slot.GOAL.heading) && !hasExplicitDetail(prose)) {
                result = new Result(result.prompt(), halfBudget(maxTokens), result.quality(), result.feedback());
            }
        }
        return separated.appendCode(result);
    }

    private static int halfBudget(int maxTokens) {
        return Math.min(maxTokens, Math.max(300, maxTokens / 2));
    }

    private static Result passthrough(Prepared prepared, int originalMax, int budget, boolean clear) {
        var feedback = new ArrayList<>(prepared.feedback());
        if (clear) {
            feedback.add(new Feedback(ALREADY_OPTIMIZED, "형식과 목적이 명확해 추가 구조화를 생략했습니다."));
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
        String comparable = PROTECTED_TOKEN.matcher(text).replaceAll("식별정보");
        return prepared.sentences().size() == 1 && comparable.codePointCount(0, comparable.length()) <= 60
            && !BROAD.matcher(text).matches()
            && !hasExplicitFormat(text) && !PromptDetails.hasTechnicalDetails(text)
            && (CLEAR_REQUEST.matcher(text).matches() || text.length() > 12 && !requestNeedsStructure(text));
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
        var route = FAST_ROUTE.matcher(String.join(" ", prepared.sentences()));
        if (route.matches()) {
            return routePrompt(route.group("origin"), route.group("destination"), route.group("time"), maxTokens, feedback);
        }
        var directRoute = DIRECT_ROUTE.matcher(prose);
        if (directRoute.matches()) {
            return routePrompt(directRoute.group("origin"), directRoute.group("destination"), null, maxTokens, feedback);
        }
        var unique = prepared.sentences();
        boolean courtesyRemoved = feedback.stream().anyMatch(item -> item.type() == BOILERPLATE_REMOVED);
        boolean duplicate = feedback.stream().anyMatch(item -> item.type() == REDUNDANCY_DETECTED);
        var log = prepared.log();
        boolean vague = unique.stream().anyMatch(sentence -> VAGUE.matcher(sentence).find());
        if (vague) {
            feedback.add(new Feedback(MISSING_CONSTRAINTS, "분량이 중요하다면 핵심 10개 항목 이내처럼 구체적인 제약을 지정해 주세요."));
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
            && classified.implementation();
        var requirements = new ArrayList<String>();
        for (String sentence : contentSentences) {
            if (implementation && Clarification.isGuideField(sentence)) {
                // JSON in an API input field describes the implementation, not the format of the answer.
                slots.get(Slot.CONSTRAINT).add(sentence);
                continue;
            }
            requirements.add(sentence);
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
                formats.add("형식: " + (format.group("name") == null ? format.group("literal") : format.group("name")));
            }
            OUTPUT_LENGTH.matcher(sentence).results().forEach(limit -> lengths.add("분량: " + limit.group().strip()));
        }
        slots.get(Slot.FORMAT).addAll(formats);

        String cleaned = String.join("\n", unique);
        boolean explicitFormat = !formats.isEmpty();
        boolean architectureRequest = classified.architecture();
        var intent = classified.intent();
        var explanation = contentSentences.stream().map(RequestClauses::explanation)
            .flatMap(java.util.Optional::stream).findFirst();
        String defaultFormat = null;
        if (!explicitFormat && (enrich || architectureRequest || hasCode || log.present())) {
            defaultFormat = intent.format;
            if (architectureRequest) {
                defaultFormat = PromptDetails.ARCHITECTURE_FORMAT;
            } else if (implementation) {
                defaultFormat = "구성: 구현 코드 → 동작 확인 방법";
            } else if (intent == Intent.COMPARISON_DECISION && PromptDetails.hasNamedComparison(cleaned)) {
                defaultFormat = "구성: 선택지별 장단점 비교 → 요구 조건에 맞는 선택과 근거";
            } else if (log.present()) {
                defaultFormat = "구성: 로그 근거 → 원인 분석 → 수정 방법 및 검증 절차";
            } else if (PromptDetails.misreportedCost(cleaned)) {
                defaultFormat = "구성: 비용 증감 판정 기준 → 정보 보완 안내 → 검증 사례";
            } else if (hasCode && intent == Intent.ANALYSIS_DEBUG) {
                defaultFormat = CODE_DEBUG_FORMAT;
            } else if (explanation.isPresent()) {
                defaultFormat = "구성: 핵심 개념 → 적용 절차 → 주의 사항";
            }
            if (intent == Intent.SUMMARY_EXTRACT && (lengthSuggestion || !lengths.isEmpty())) {
                defaultFormat = "구성: 핵심 요약 불릿 포인트";
            }
        }
        boolean structured = unique.size() > 1 || lengthSuggestion || defaultFormat != null || explicitFormat
            || PromptDetails.hasTechnicalDetails(cleaned);
        boolean conciseRefundGuide = false;
        if (structured) {
            var goals = List.copyOf(slots.get(Slot.GOAL));
            var audience = goals.stream().filter(goal -> AUDIENCE.matcher(goal).find()).toList();
            var objectives = goals.stream().filter(goal -> !audience.contains(goal)).toList();
            var details = PromptDetails.extract(String.join("\n", requirements), objectives, requirements,
                implementation ? "구현" : intent.title, architectureRequest,
                prepared.input().code().blocks());
            var conditions = slots.get(Slot.CONSTRAINT);
            conditions.removeIf(condition -> details.represented().contains(condition) || details.constraints().stream()
                .anyMatch(extracted -> extracted.endsWith(": " + condition)));
            conditions.replaceAll(PromptDetails::requirement);
            conditions.addAll(0, details.constraints());
            if (log.present()) {
                conditions.add("진단 로그: " + String.join("\n  ", log.evidence()));
            }
            conditions.addAll(lengths);
            if (lengthSuggestion) {
                conditions.add(SUGGESTED_LIMIT);
            }
            slots.get(Slot.GOAL).clear();
            String purpose = log.present() && (objectives.isEmpty() || details.purpose().equals(intent.title))
                ? log.subject() + " " + intent.title : details.purpose();
            slots.get(Slot.GOAL).add(details.refundGuide() ? purpose : "목적: " + purpose);
            audience.stream().filter(goal -> !details.represented().contains(goal))
                .map(PromptDetails::requirement).map(topic -> topic.replaceFirst("^(?:대상|독자)(?:은|는|:|：)\\s*", ""))
                .filter(topic -> !topic.isBlank()).distinct().forEach(topic -> slots.get(Slot.GOAL).add("대상: " + topic));
            for (String goal : objectives) {
                String topic = PromptDetails.requirement(goal);
                String subject = topic.replaceFirst("(?:의|\\s+)(?:\\s*)원인(?:을|이)?$", "").strip();
                if (details.represented().contains(goal) || topic.isBlank()
                        || conditions.stream().anyMatch(condition -> condition.endsWith(topic))) {
                    continue;
                }
                if (!details.purpose().contains(subject)) {
                    conditions.add("고려 사항: " + topic);
                }
            }
            boolean concise = !hasExplicitDetail(cleaned);
            if (explanation.filter(RequestClauses.Explanation::simple).isPresent()) {
                conditions.add("답변 범위: " + (concise ? "서론 없이 " : "") + "이해하기 쉬운 용어로 설명");
            } else if (concise) {
                conditions.add(details.refundGuide() ? PromptDetails.REFUND_FOCUS : CONCISE);
            }
            String context = timeContext(cleaned);
            if (context != null && OPTIONS.matcher(cleaned).find()) {
                conditions.add(context);
            }
            if (details.refundGuide() && !explicitFormat) {
                slots.get(Slot.FORMAT).add(PromptDetails.REFUND_FORMAT);
                conciseRefundGuide = concise;
            } else if (defaultFormat != null) {
                slots.get(Slot.FORMAT).add(defaultFormat);
            }
            var representedContents = new LinkedHashSet<String>();
            slots.get(Slot.GOAL).stream().map(PromptDetails::contentKey).forEach(representedContents::add);
            conditions.removeIf(String::isBlank);
            conditions.removeIf(condition -> !representedContents.add(PromptDetails.contentKey(condition)));
            // Validate each natural-language slot before merging. Never rewrite a log or a code block.
            if (slots.values().stream().flatMap(List::stream).anyMatch(NounPhraseNormalizer::unresolved)) {
                return Clarification.unparsed(prepared, maxTokens);
            }
            mergeRelatedConditions(conditions);
        }
        String optimized = structured ? render(slots, enrich) : cleaned;
        if (!optimized.equals(cleaned)) {
            feedback.add(new Feedback(CONTEXT_REORDERED, "목적 및 대상, 핵심 제약사항, 출력 형식 순서로 정리했습니다."));
        }

        boolean unresolved = contentSentences.stream().anyMatch(sentence -> VAGUE.matcher(sentence).find());
        int optimizedMax = maxTokens;
        if (!unresolved) {
            int itemLimit = lengthSuggestion ? 10 : explicitLimit(unique);
            if (itemLimit > 0) {
                optimizedMax = Math.min(maxTokens, Math.max(256, itemLimit * 80));
            } else if (conciseRefundGuide && unique.stream().noneMatch(PromptRules::hasConflictingLimit)) {
                // Leave room for the comparison and code example in the three-part format.
                optimizedMax = Math.min(maxTokens, CONCISE_REFUND_GUIDE_MAX_TOKENS);
            }
        }
        int ambiguityPenalty = vague ? 15 : 0;
        int before = 100 - ambiguityPenalty - (courtesyRemoved ? 10 : 0) - (duplicate ? 10 : 0);
        int after = 100 - (unresolved && vague ? 15 : 0);
        return new Result(optimized, optimizedMax, new Quality(before, after), feedback);
    }

    private static Result routePrompt(String origin, String destination, String time, int maxTokens, List<Feedback> feedback) {
        var constraints = new ArrayList<String>();
        if (time != null) {
            constraints.add("출발 시각: " + (normalizedTime(time).isEmpty() ? time : normalizedTime(time) + " (" + time + ")") + " 퇴근 후");
            constraints.add(timeContext(time + " 퇴근"));
        }
        constraints.add(CONCISE);
        String optimized = """
            ### 1. 목적 및 대상
            - 목적: 가장 빠른 이동 경로 추천
            - 출발지: %s
            - 도착지: %s

            ### 2. 핵심 제약사항 (필수 반영)
            - %s

            ### 3. 출력 형식
            - %s
            """.formatted(origin.strip(), destination.strip(), String.join("\n- ", constraints), RANKED_OPTIONS).strip();
        return new Result(optimized, maxTokens, new Quality(90, 100),
            List.of(new Feedback(CONTEXT_REORDERED, "이동 목적과 출발·도착 조건을 추출했습니다.")));
    }

    private static void mergeRelatedConditions(List<String> conditions) {
        for (var label : List.of("문제 현상: ", "고려 사항: ")) {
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
        ANALYSIS_DEBUG("원인 분석 및 해결 방안 도출", "구성: 1) 발생 원인 요약 → 2) 대안별 트레이드오프 비교 → 3) 해결 코드/조치 방안"),
        COMPARISON_DECISION("비교 및 추천", RANKED_OPTIONS),
        SUMMARY_EXTRACT("핵심 요약", "구성: 핵심 요약 불릿 포인트 (최대 5개 항목)"),
        GENERATION_DRAFT("초안 작성", "구성: 즉시 활용 가능한 초안 1건 (핵심 전달 사항 3~4문장 이내)");

        private final String title;
        private final String format;

        Intent(String title, String format) {
            this.title = title;
            this.format = format;
        }
    }

    private static boolean hasExplicitDetail(String text) {
        return text.contains("자세히") || text.contains("상세히") || text.contains("상세하게");
    }

    private static String timeContext(String text) {
        String time = normalizedTime(text);
        String clock = time.isEmpty() ? "" : " (" + time + ")";
        if (text.contains("퇴근")) return "혼잡도: 퇴근 시간대" + clock + "의 교통 정체와 혼잡도 고려";
        if (text.contains("출근")) return "혼잡도: 출근 시간대" + clock + "의 교통 정체와 혼잡도 고려";
        if (text.contains("점심")) return "혼잡도: 점심 시간대" + clock + "에 혼잡도가 달라질 수 있음을 고려";
        return time.isEmpty() ? null : "시간대: " + time + " 기준의 교통과 혼잡도 고려";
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
        return LocalTime.of(hour % 12 + (clock.group(1).equals("오후") ? 12 : 0), minute).toString();
    }

    private static boolean isStandaloneLengthHint(String sentence) {
        return SHORT_LIMIT.matcher(sentence).lookingAt()
            && sentence.matches("너무\\s*길지\\s*않게(?:\\s*(?:해\\s*(?:줘(?:요)?|주세요)|부탁(?:드려요|드릴게요|해|합니다|드립니다)))?[.!?。！？]*");
    }

    private static boolean hasConflictingLimit(String sentence) {
        return ITEM_LIMIT.matcher(sentence).find() || sentence.contains("자세히")
            || sentence.matches(".*\\d+\\s*(?:항목|개|자|줄|토큰).*");
    }

    private static Slot classify(String sentence) {
        if (AUDIENCE.matcher(sentence).find()) {
            return Slot.GOAL;
        }
        if (sentence.contains("체크리스트") && !sentence.contains("표로") && !sentence.contains("마크다운")) {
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
            if (slot == Slot.CONSTRAINT) output.append(" (필수 반영)");
            for (String sentence : slots.get(slot)) {
                String label = switch (slot) {
                    case GOAL -> "";
                    case CONSTRAINT -> "조건";
                    case FORMAT -> "형식";
                };
                output.append("\n- ").append(!enrich || label.isEmpty() || sentence.startsWith("1)")
                        || sentence.equals(PromptDetails.REFUND_FOCUS) || sentence.matches("^[가-힣 ]{1,12}: .*")
                        ? "" : label + ": ")
                    .append(sentence);
            }
        }
        return output.toString();
    }

    private enum Mode { STRUCTURED, COMPACT, ADAPTIVE }

    private enum Slot {
        GOAL("### 1. 목적 및 대상"),
        CONSTRAINT("### 2. 핵심 제약사항"),
        FORMAT("### 3. 출력 형식");

        private final String heading;

        Slot(String heading) {
            this.heading = heading;
        }
    }

    public record ProtectedPrompt(String protectedText, CodeBlockPreservingOptimizer.SeparatedPrompt code) {}

    public record Prepared(ProtectedPrompt input, String cleanedText, String prose, List<String> sentences,
                           List<Feedback> feedback, DiagnosticLog log) {}

    public record Classified(Prepared prepared, Intent intent, boolean architecture, boolean implementation, TaskComplexity complexity,
                             int inputTokens) {}
    public record Result(String prompt, int maxTokens, Quality quality, List<Feedback> feedback) {
        public Result {
            feedback = List.copyOf(feedback);
        }
    }
}

