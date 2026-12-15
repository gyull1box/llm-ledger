package com.example.llmledger.domain.preflight;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.regex.Pattern;

import static com.example.llmledger.domain.preflight.PreflightPolicy.rule;

/** Raw clause roles. No style conversion or prompt rendering until the gate accepts the request. */
record CompilerRequest(CompilerInput input, List<Action> actions, List<String> background,
                       List<String> limits, List<String> clauses) {
    record Action(String target, String verb) {}
    record Question(String question, String guide) {}
    sealed interface Decision permits Clarify, Ready {}
    record Clarify(List<Question> questions) implements Decision {
        Clarify { questions = List.copyOf(questions); }
    }
    record Ready() implements Decision {}

    private static final Pattern CLAUSE = Pattern.compile(
        "(?<=[.!?。！？])\\s+|\\R+|(?<=주고|주시고|말고|넣고|빼고|제외하고|없이|금지|주세요|줘|거든|이야)[,，;]?\\s+|[,，;]\\s+(?=[^,，;]*(?:마세요|말아|제외|금지))");
    private static final Pattern FORMAT = Pattern.compile(
        "(?:[가-힣]+(?:하게|히|게|말투로|어조로|하지)|않게|너무|잘|짧게|적당히|정중한|친근한|말투로|어조로|좀|꼭|글|내용|결과|문장|형식|부탁|이거|이걸|이것|그걸|이)[을를은는]?");
    static final Pattern TONE = Pattern.compile(
        "(?<!\\S)(?:(?:너무\\s*)?[가-힣]+지\\s*않게|(?:[가-힣]+\\s+있는|[가-힣]+(?:한|운|인|적|된|른|는))\\s*(?:말투|어조|문체|말|어휘|단어)(?:으?로만?|로)|(?:부드럽|친근하|정중하|친절하|공손하)게)(?=\\s|$)");
    private static final Pattern SECTION = Pattern.compile("^# (Role|Task|Context|Constraints)$");
    private static final Pattern TASK_LABEL = Pattern.compile("^(?:요청|작업|목적|지시)\\s*[:：]\\s*");
    private static final Pattern PARTICLE = Pattern.compile("[을를]$");

    CompilerRequest {
        actions = List.copyOf(actions);
        background = List.copyOf(background);
        limits = List.copyOf(limits);
        clauses = List.copyOf(clauses);
    }

    static CompilerRequest parse(CompilerInput input) {
        var actions = new ArrayList<Action>();
        var facts = new ArrayList<String>();
        var limits = new ArrayList<String>();
        var clauses = new ArrayList<String>();
        String section = "";
        for (String part : CLAUSE.split(input.instructions())) {
            String clause = part.strip().replaceFirst("^(?:[-*•]|\\d+[.)])\\s+", "").replaceFirst("[.!?。！？]+$", "").strip();
            if (clause.isBlank()) continue;
            if (SECTION.matcher(clause).matches()) {
                section = clause;
                continue;
            }
            clauses.add(clause);
            if (section.equals("# Constraints")) {
                limits.add(clause);
                continue;
            }
            if (section.equals("# Context") || section.equals("# Role")) {
                facts.add(section.equals("# Role") ? "역할: " + clause : clause);
                continue;
            }
            String command = TASK_LABEL.matcher(clause).replaceFirst("");
            var action = rule("compiler.action").matcher(command);
            var noun = rule("compiler.noun-task").matcher(command);
            String verb = null;
            int start = -1;
            if (action.find()) {
                start = action.start();
                verb = action.group("verb");
                if (verb == null) verb = switch (action.group("plain")) {
                    case "알려" -> "안내";
                    case "고쳐", "바꿔" -> "수정";
                    case "뽑아" -> "추출";
                    case "보여" -> "제시";
                    case "찾아" -> "검색";
                    case "골라" -> "선택";
                    case "봐", "살펴봐" -> "검토";
                    case "살려" -> "복구";
                    default -> "작성";
                };
            } else if (noun.find() && !rule("compiler.constraint").matcher(command).find()) {
                start = noun.start();
                verb = noun.group(1);
            }
            if (verb != null) {
                String target = command.substring(0, start).strip();
                if (rule("compiler.format").matcher(target).matches() && verb.matches("작성|제시|출력|정리")) {
                    limits.add(target);
                    continue;
                }
                if (target.matches(".*(?:하지|지)\\s*말고$") || rule("style.negative").matcher(target).find()
                        && target.matches(".*(?:말투|이모지|전문\\s*용어|어조|문장).*") && !target.contains("대상")) {
                    limits.add(clause);
                } else {
                    actions.add(new Action(target, verb));
                }
            } else if (TONE.matcher(clause).matches() || InstructionBrief.CHOICE.matcher(clause).find()
                    || rule("compiler.constraint").matcher(clause).find()
                    || rule("compiler.limit").matcher(clause).find()
                    || rule("style.negative").matcher(clause).find() || rule("compiler.preference").matcher(clause).find()) {
                limits.add(clause);
            } else if (!rule("prompt.emotion").matcher(command).find()
                    && command.matches(".*(?:왜|원인|어떻게|어떤|차이|장단점).*")
                    && (part.strip().endsWith("?") || command.endsWith("지"))) {
                actions.add(new Action(command, command.matches(".*(?:어떤|차이|장단점).*") ? "비교" : "분석"));
            } else {
                facts.add(clause);
            }
        }
        return new CompilerRequest(input, actions, facts, limits, clauses);
    }

    Decision decide() {
        var questions = questions();
        return questions.isEmpty() ? new Ready() : new Clarify(questions);
    }

    private List<Question> questions() {
        if (RequestClarity.inconsistent(clauses) || conflictingTone()) return List.of(
            new Question("충돌하는 지시 중 어떤 조건을 우선할까요?", "조건: [우선할 기준]"));
        String text = input.instructions();
        boolean hasData = !input.data().isEmpty();
        boolean source = InstructionList.refersToSource(text) || rule("compiler.reference").matcher(text).find()
            || rule("evidence.reference").matcher(text).find();
        if (!hasData && source) {
            if (text.contains("로그") || text.contains("트레이스"))
                return List.of(new Question("분석할 로그를 붙여 주시겠어요?", "로그: [실제 로그]"));
            if (text.contains("코드") || text.contains("함수"))
                return List.of(new Question("검토할 코드와 관련 오류를 제공해 주시겠어요?", "코드: [대상 코드]"));
            return List.of(new Question("작업에 사용할 원문을 붙여 주시겠어요?", "원문: [작업에 사용할 실제 내용]"));
        }
        boolean task = !actions.isEmpty();
        boolean generation = actions.stream().anyMatch(a -> a.verb().matches("작성|제작|생성|개발|구현|구축|설계|기획"));
        boolean scope = specifiedScope();
        boolean subject = actions.stream().anyMatch(a -> concrete(a.target()))
            || background.stream().anyMatch(CompilerRequest::concrete);
        if (!hasData && !subject && !scope && actions.stream().anyMatch(a -> !a.target().isBlank()
                && !rule("ask.generic").matcher(a.target().replace(" ", "")).matches())) {
            return List.of(new Question("어떤 주제나 내용을 다룰까요?", "주제: [전달할 핵심 내용]"),
                new Question("누구에게 어떤 결과물을 전달할까요?", "요청: [대상과 원하는 결과물]"));
        }
        if (!hasData && generation && !scope && !namedDeliverable()) {
            return List.of(new Question("어떤 환경에서 누가 어떤 목적으로 사용할 결과물인가요?", "환경: [사용 환경과 대상]"),
                new Question("필요한 작업 범위와 필수 내용 또는 입출력 조건은 무엇인가요?", "범위: [포함할 내용과 필요한 동작]"));
        }
        boolean target = hasData || subject || scope;
        var missing = new ArrayList<Question>();
        if (!task) missing.add(new Question("어떤 작업을 수행할까요?", "요청: [수행할 작업]"));
        if (!target) missing.add(new Question("어떤 대상이나 자료에 적용할까요?", "대상: [주제 또는 입력 자료]"));
        if (!missing.isEmpty()) return List.copyOf(missing);
        return List.of();
    }

    // A topic or an audience can qualify a deliverable. A medium, tone or length alone cannot.
    private boolean namedDeliverable() {
        if (actions.stream().distinct().count() != 1) return false;
        var action = actions.getFirst();
        if (rule("task.action").matcher(input.instructions()).find() || action.verb().matches("개발|구현|구축")) return false;
        String subject = subjectWords(action.target()).replaceFirst("[을를]$", "");

        if (background.stream().anyMatch(s -> s.matches("^(?:대상|주제|독자|용도|목표)\\s*[:：].+")
                && !s.matches(".*[:：]\\s*\\[.*]"))) return true;
        int boundary = subject.lastIndexOf(' ');
        if (boundary < 1) return false;
        String topic = subject.substring(0, boundary);
        if (topic.endsWith("할") || topic.endsWith("보낼") || topic.endsWith("쓸")) return false;
        if (rule("ask.generic").matcher(subject.substring(boundary + 1)).matches() && !topic.contains(" ")) return false;
        return concrete(topic);
    }

    private boolean specifiedScope() {
        for (String clause : clauses) {
            var label = rule("field.label").matcher(clause);
            if (label.find()) {
                String value = clause.substring(label.end()).strip();
                if (value.isBlank() || rule("field.empty").matcher(value).matches()) continue;
                if (clause.matches("^(?:범위|필수 내용|입출력|요구사항|조건)\\s*[:：].+")) return true;
                if (rule("create.named").matcher(clause).find()) continue;
            }
            if (rule("create.cosmetic").matcher(clause).find() || StyleDirective.positive(clause) != null) continue;
            if (clause.matches(".*(?:[가-힣](?:하면|되면|을 때|는 경우)|(?:보장|위한|지원하는|표시하는|하는|되는)\\s+\\S+"
                    + "|(?:포함|반영|필수|명시|입력|출력|제외)(?:해|할|해야|하여|\\s|$)|(?:부터|까지)\\s+\\S+).*")) return true;
            if (background.contains(clause) && !ImplementationContext.labeled(clause) && concrete(clause)
                    && !rule("prompt.emotion").matcher(clause).find()
                    && clause.matches(".*(?:[가-힣]{2,}\\s+\\S+|\\d+\\S+).*")) return true;
        }
        return false;
    }

    private boolean conflictingTone() {
        var tones = new HashMap<String, Boolean>();
        for (String clause : clauses) {
            var tone = rule("compiler.style-conflict").matcher(clause);
            while (tone.find()) {
                boolean positive = !rule("style.negative").matcher(clause).find();
                String key = switch (tone.group()) {
                    case "반말" -> "존댓말";
                    case "문어체" -> "구어체";
                    case "비격식", "격의없" -> "격식";
                    default -> tone.group();
                };
                if (!key.equals(tone.group())) positive = !positive;
                var previous = tones.put(key, positive);
                if (previous != null && previous != positive) return true;
            }
        }
        return false;
    }

    private static String subjectWords(String value) {
        String subject = rule("compiler.limit").matcher(rule("compiler.format").matcher(value).replaceAll("")).replaceAll("");
        subject = TONE.matcher(subject).replaceAll("");
        return rule("compiler.preference").matcher(subject).replaceAll("").replaceAll("\\s+", " ").strip();
    }

    static boolean unspecifiedFailure(String subject) {
        return subject.matches("(?:이거\\s*)?(?:왜\\s*)?안\\s*(?:되는지|됐는지|되는\\s*이유)");
    }

    private static boolean concrete(String value) {
        String subject = subjectWords(value);
        if (subject.isBlank() || rule("field.empty").matcher(subject).matches()
                || java.util.Arrays.stream(subject.split(" ")).allMatch(word -> FORMAT.matcher(word).matches())
                || rule("prompt.small-talk").matcher(subject).matches() || rule("prompt.aside").matcher(subject).matches()) return false;
        subject = rule("prompt.leading-noise").matcher(subject + " ").replaceFirst("").strip();
        if (unspecifiedFailure(subject)) return false;
        if (subject.isEmpty() || subject.matches("(?:안녕하세|감사합니|수고하십니).*|(?:이거|그거|이걸|이것|그걸|이|저|그)?\\s*(?:좀|잘|빨리|다시)*")) return false;
        String key = PARTICLE.matcher(subject).replaceFirst("").replace(" ", "");
        return !rule("ask.generic").matcher(key).matches() && !rule("ask.deliverable").matcher(key).matches()
            && !key.matches("(?:어떡해요?|어쩌죠|도와주세요)[ㅠㅜ]*");
    }
}
