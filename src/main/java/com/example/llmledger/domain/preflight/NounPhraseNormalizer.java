package com.example.llmledger.domain.preflight;

import java.util.regex.Pattern;

/** Normalize natural language only. Code, quoted literals and diagnostic evidence bypass these rules. */
final class NounPhraseNormalizer {
    private static final Pattern END = Pattern.compile("[.,!?。！？]+$");
    private static final Pattern INSTRUCTION = Pattern.compile(
        "(?:해\\s*)?달라고\\s*(?:꼭\\s*)?(?:넣어|적어|포함해|명시해)\\s*주세요$");
    private static final Pattern CHECK = Pattern.compile(
        "(?:꼭\\s*)?(?:체크해야\\s*하고|(?:체크해|확인해|신경\\s*써|반영해)\\s*주세요)$");
    private static final Pattern RECEIPT = Pattern.compile(
        "(?:보내\\s*주셨어요|연락\\s*주셨어요|문의하셨는데|접수되었어요)$");
    private static final Pattern WRITE = Pattern.compile("(?:써|작성해)\\s*(?:주세요|줘요?)$");
    private static final Pattern POLITE = Pattern.compile(
        "(?:알려\\s*주세요|부탁(?:드려요|드립니다)|해\\s*(?:주세요|줘요?))$");
    private static final Pattern EVENT_RISK = Pattern.compile(
        "(?<event>.+?)(?:하는데|할\\s*예정인데|할\\s*때|하는\\s*날|예정인데)\\s+"
            + "(?<risk>장애|오류|에러|지연|충돌|누락|중단|실패)(?:가|이)?\\s*"
            + "(?:나면|생기면|발생하면|발생할까\\s*봐|날까\\s*봐)\\s*"
            + "(?:큰일(?:이라서요|이에요|입니다|나요)|걱정(?:이라서요|이에요|입니다|돼요|됩니다))");
    private static final Pattern TIME_PARTICLE = Pattern.compile(
        "(요일|오늘|내일|모레|\\d{1,2}일|\\d{1,2}시|\\d{1,2}분)에(?=\\s)");
    private static final Pattern SHARED_REVIEW = Pattern.compile(
        "팀(?:이랑|하고|과)\\s*([가-힣A-Za-z0-9]+팀)(?:이)?\\s*(?:같이|함께)\\s*볼\\s+");
    private static final Pattern NOMINAL_ENDING = Pattern.compile(
        "(예정|필요|발생|실패|증가|감소|지연|중단|불가능|가능)(?:해요|합니다|이에요|이라서요|해서요|돼요|됩니다)$");
    private static final Pattern DURATION = Pattern.compile(
        "[을를]\\s+(\\d+\\s*(?:일|주|개월|년|시간)(?:간|\\s*동안)?)\\s+([가-힣]{2,8})해야\\s*(?:합니다|해요)$");
    private static final Pattern CHANGE = Pattern.compile(
        "(?:[이가]\\s+|\\s+)(?<degree>(?:너무\\s+)?(?:심하게|크게|급격히|많이)\\s+)?"
            + "(?<verb>올라가|늘어나|증가하|줄어들|떨어지|감소하|느려지|늦어지|끊기|멈추|밀리)"
            + "(?:고\\s*있(?:는데|어요|습니다|네요)|는데|네요|요|죠|고)$");
    private static final Pattern DUTY = Pattern.compile("([가-힣]{2,10})해야\\s*(?:합니다|해요|돼요|하는데|됩니다)$");
    private static final Pattern IMPERATIVE = Pattern.compile(
        "(넣어|적어|담아|빼|지워|보여|보내|바꿔|바꾸어|고쳐|살펴봐|봐|찾아|줄여|늘려|잠가)\\s*(?:줘요?|주세요|주시겠어요|주실래요)$");
    private static final Pattern FORBIDDEN = Pattern.compile(
        "(바꾸|[가-힣]{2,8}하)(?:면\\s*안\\s*(?:돼요|됩니다)|지\\s*마세요)$");
    private static final Pattern PREDICATE = Pattern.compile(
        "(?<=\\p{IsHangul})(?:하|되)(?:고\\s*있(?:어요|습니다|는데|네요)|는데|네요|죠|였어요|었습니다)$"
            + "|(?<=\\p{IsHangul})(?:합니다|했습니다|됐습니다|됐어요|해요|돼요|이에요|예요|이네요|입니다|됩니다|하였습니다|되었습니다)$");
    private static final Pattern UNRESOLVED = Pattern.compile(
        "(?:주세요|주실래요|줘요?|할까요|을까요|나요|는데요?|거든요|네요|잖아요|났어|주고|말고|한\\s*번에\\s*다|"
            + "습니다|합니다|됩니다|입니다|드립니다|이에요|예요|어요|아요|해요|돼요|하시죠|해줄래|한다|된다)"
            + "(?=[.!?。！？]*$)|(?:해\\s*주세요|줄\\s*수\\s*있을까|해\\s*줘요?)(?=\\s|[.!?。！？])");
    private static final Pattern PAST = Pattern.compile("([가-힣])(?:습니다|어요)$");

    private NounPhraseNormalizer() {}

    static boolean unresolved(String bullet) {
        return !bullet.startsWith("진단 로그: ") && !bullet.startsWith("원문: ")
            && (UNRESOLVED.matcher(bullet).find() || bullet.matches(".*지\\s*마(?:세요)?[.!?]*$"));
    }

    static String normalize(String clause) {
        String text = END.matcher(clause.strip()).replaceFirst("");
        var risk = EVENT_RISK.matcher(text);
        if (risk.matches()) {
            String event = TIME_PARTICLE.matcher(risk.group("event")).replaceAll("$1").strip();
            return event + " 시 " + risk.group("risk") + " 발생 상황";
        }
        var instruction = INSTRUCTION.matcher(text);
        if (instruction.find()) {
            String subject = text.substring(0, instruction.start()).strip()
                .replaceFirst("문의는(?=\\s)", "문의 시")
                .replaceFirst("(<PHONE_\\d+>)으?로\\s*연락$", "$1 연락")
                .replaceFirst("[을를]\\s+(제출|전송|등록)$", " $1");
            return (subject + " 안내 필수 포함").strip();
        }
        var check = CHECK.matcher(text);
        if (check.find()) {
            return (object(text.substring(0, check.start())) + " 필수 확인 및 반영").strip();
        }
        var receipt = RECEIPT.matcher(text);
        if (receipt.find()) {
            String subject = text.substring(0, receipt.start()).strip()
                .replaceFirst("^고객님이\\s+", "고객 ")
                .replaceFirst("(?<=요청)이$", "")
                .replaceAll(">\\s*이랑\\s+", "> 및 ");
            return (subject + " 접수 건 기준").strip();
        }
        var write = WRITE.matcher(text);
        if (write.find()) {
            String subject = text.substring(0, write.start()).strip()
                .replaceFirst("된다는\\s+안내(?=\\s)", " 안내")
                .replaceFirst("[을를]\\s+정중하게$", " 정중하게");
            return (object(subject) + " 작성").strip();
        }
        var polite = POLITE.matcher(text);
        if (polite.find()) {
            String subject = text.substring(0, polite.start()).strip();
            if (subject.endsWith("정중하게")) {
                return subject + " 작성";
            }
            if (polite.group().startsWith("부탁") && (subject.endsWith("을") || subject.endsWith("를"))) {
                String noun = object(subject);
                return noun.matches(".*(?:포함|반영|추가|제외|검토)") ? noun : noun + " 반영";
            }
        }
        return text;
    }

    static String sharedReview(String topic) {
        return SHARED_REVIEW.matcher(topic).replaceFirst("팀과 $1 공동 검토용 ");
    }

    static String finish(String topic) {
        String nominal = DURATION.matcher(topic).replaceFirst(" $1 $2 필수");
        var command = IMPERATIVE.matcher(nominal);
        if (command.find()) {
            String action = switch (command.group(1)) {
                case "넣어", "담아" -> "포함";
                case "적어" -> "기재";
                case "빼" -> "제외";
                case "지워" -> "삭제";
                case "보여" -> "제시";
                case "보내" -> "발송";
                case "바꿔", "바꾸어" -> "변경";
                case "고쳐" -> "수정";
                case "찾아" -> "검색";
                case "줄여" -> "축소";
                case "늘려" -> "확대";
                case "잠가" -> "잠금";
                default -> "검토";
            };
            return (object(nominal.substring(0, command.start())) + " " + action).strip();
        }
        var forbidden = FORBIDDEN.matcher(nominal);
        if (forbidden.find()) {
            String action = forbidden.group(1).equals("바꾸") ? "변경" : forbidden.group(1).replaceFirst("하$", "");
            return (object(nominal.substring(0, forbidden.start())) + " " + action + " 금지").strip();
        }
        nominal = NOMINAL_ENDING.matcher(nominal).replaceFirst("$1")
            .replaceFirst("(\\S+?)[이가]\\s*(?:났어|났네|나더라|생겼어|발생했어)[.!?]*$", "$1")
            .replaceFirst("(\\S+)했는데$", "$1 접수")
            .replaceAll("[을를]\\s+([가-힣]{2,8})하기\\s*전에?\\s+", " $1 전 ")
            .replaceFirst("[을를]\\s+([가-힣]{2,8}해야\\s*\\S+)$", " $1")
            .replaceFirst("([가-힣]{2,8})할\\s*수\\s*없(?:어요|습니다)$", "$1 불가")
            .replaceFirst("([가-힣]{2,8})할\\s*수\\s*있(?:어요|습니다)$", "$1 가능")
            .replaceFirst("[을를]\\s*어떻게\\s*바꿔야\\s*할지$", " 변경 방법")
            .replaceFirst("(\\S+)\\s+됐어요$", "$1 완료")
            .replaceFirst("([가-힣]+)인데$", "$1")
            .replaceFirst("(?<=줄|개|자|문장|항목)로$", " 제한")
            .replaceFirst("([가-힣]+)하려고\\s*하는데$", "$1 예정")
            .replaceFirst("(\\S+)려고\\s*하는데$", "$1려는 계획")
            .replaceFirst("[을를]\\s+([가-힣]{2,8})하고\\s*있(?:습니다|어요)$", " $1")
            .replaceFirst("([가-힣]+)할\\s*예정(?:이에요|입니다)?$", "$1 예정")
            .replaceFirst("(장애|오류|에러)(?:가|이)?\\s*(?:나요|났어요|생겼어요)$", "$1 발생")
            .replaceFirst("(장애|오류|에러|NPE)[이가]?\\s*나는데$", "$1 발생")
            .replaceFirst("([가-힣]+)지\\s*않(?:아요|습니다)$", "$1지 않음")
            .replaceFirst("(문제|이슈)(?:가|이)?\\s*있(?:어요|어|습니다)$", "$1 발생")
            .replaceFirst("^(?:현재\\s+)?(?:우리가|저희가|저희\\s*팀에서)\\s*(?:쓰|사용하)고\\s*있는\\s+", "")
            .replaceFirst("자꾸\\s+(?=\\S+는데$)", "반복적으로 ")
            .replaceFirst("(?:\\s+현상)?[이가]\\s*발생(?:해서|하여|해)\\s+", " 발생으로 ")
            .replaceFirst("[이가]\\s*(?:늘어납니다|올라갑니다|늘어났어요|늘어났습니다|올라갔어요|올라갔습니다)$", " 증가")
            .replaceFirst("[이가]\\s*(?:줄어듭니다|감소했습니다|줄었어요|줄었습니다)$", " 감소")
            .replaceFirst("[이가]\\s*(?:끊깁니다|끊겼어요|끊겼습니다)$", " 끊김")
            .replaceFirst("[이가]\\s*(?:느려졌어요|느려졌습니다|밀립니다)$", " 지연")
            .replaceFirst("됐다고\\s*문의하셨(?:습니다|어요)$", " 관련 문의 접수")
            .replaceFirst("하셨(?:습니다|어요)$", "")
            .replaceFirst("해\\s*(?:주고|주실래요|줄\\s*수\\s*있나요)$", "");
        var change = CHANGE.matcher(nominal);
        if (change.find()) {
            String effect = switch (change.group("verb")) {
                case "올라가", "늘어나", "증가하" -> change.group("degree") == null ? "증가" : "급증";
                case "줄어들", "떨어지", "감소하" -> change.group("degree") == null ? "감소" : "급감";
                case "끊기" -> "끊김";
                case "멈추" -> "정지";
                default -> "지연";
            };
            return nominal.substring(0, change.start()) + " " + effect;
        }
        nominal = DUTY.matcher(nominal).replaceFirst(nominal.contains("반드시") || nominal.contains("꼭") ? "$1" : "$1 필수");
        nominal = PREDICATE.matcher(nominal).replaceFirst("")
            .replaceFirst("(있|없)(?:어요|습니다|는데)$", "$1음")
            .replaceFirst("(?:입니다|이에요|예요)$", "").strip();
        // A past tense syllable ends in ㅆ (index 20 among the 28 Hangul finals).
        var past = PAST.matcher(nominal);
        return past.find() && (past.group(1).charAt(0) - '가') % 28 == 20
            ? past.replaceFirst("$1음") : nominal;
    }

    private static String object(String subject) {
        return subject.strip().replaceFirst("[을를]$", "");
    }
}
