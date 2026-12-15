package com.example.llmledger.domain.preflight;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;

record ServiceInterruptionNotice(String purpose, List<String> constraints, List<String> represented) {
    private static final String CLOCK = "\\d{1,2}시(?:\\s*\\d{1,2}분)?";
    private static final Pattern INTERRUPTION = Pattern.compile(
        "(?<time>(?:(?:오늘|내일)\\s+)?(?:(?:새벽|오전|오후|저녁|밤)\\s+)?" + CLOCK
            + "\\s*부터\\s*" + CLOCK + "\\s*까지)\\s+(?<reason>.+?)\\s*(?:때문에|(?:으)?로\\s*인해)\\s+"
            + "(?<service>.+?)[이가]\\s+일시\\s*중단(?:됩니다|돼요|될\\s*예정입니다)[.!?。！？]*$");
    private static final Pattern DRAFT = Pattern.compile(
        "(?:(?<goal>.+?)하지\\s*않(?:게|도록)\\s+)?(?<channel>[^.!?\\n]{1,55}?)"
            + "(?:\\s+(?:문구|초안))?[을를]?\\s*(?:(?<tone>[가-힣]{1,8})하게\\s+)?"
            + "(?:작성해|써|만들어|생성해)\\s*(?:주세요|줘(?:요)?)[.!?。！？]*$");
    private static final Pattern STOP = Pattern.compile("^(?<service>.+?)[이가]\\s+(?:일시\\s*)?(중단|제한|지연)(?:됩니다|돼요|될 예정입니다)[.!?]*$");
    private static final Pattern FIELD = Pattern.compile("^(?<key>시간|작업 시간|일시|원인|사유|중단 사유|기간|대상|문의처|말투)\\s*[:：]\\s*(?<value>.+)$");
    private static final Pattern CONTACT = Pattern.compile(
        "(?:문의처|문의\\s*전화|고객센터\\s*연락처)\\s*(?:는|[:：])?\\s*"
            + "(?<phone><PHONE_[0-9]+>)\\s*(?:입니다|이에요|예요)?[.!?。！？]*$");

    ServiceInterruptionNotice {
        constraints = List.copyOf(constraints);
        represented = List.copyOf(represented);
    }

    static ServiceInterruptionNotice extract(List<String> sentences) {
        var interruption = firstMatch(INTERRUPTION, sentences);
        var draft = firstMatch(DRAFT, sentences);
        if (draft == null) return null;
        var stop = firstMatch(STOP, sentences);
        if (stop == null && interruption == null) return null;

        var constraints = new LinkedHashSet<String>();
        var represented = new ArrayList<>(List.of(draft.group()));
        if (interruption != null) {
            constraints.add("작업 시간: " + interruption.group("time"));
            constraints.add("중단 사유: " + interruption.group("reason"));
            represented.add(interruption.group());
        } else {
            represented.add(stop.group());
        }
        for (String sentence : sentences) {
            var field = FIELD.matcher(sentence);
            if (field.matches()) {
                constraints.add(field.group("key") + ": " + PromptDetails.requirement(field.group("value")));
                represented.add(sentence);
                continue;
            }
            var contact = CONTACT.matcher(sentence);
            if (contact.matches()) {
                constraints.add("문의처: " + contact.group("phone"));
                represented.add(sentence);
            }
        }
        if (draft.group("tone") != null) {
            constraints.add("말투: " + draft.group("tone") + "하게 작성");
        }
        if (draft.group("goal") != null) {
            constraints.add("안내 목표: " + draft.group("goal") + " 방지");
        }
        String event = interruption != null ? interruption.group("service") + " 일시 중단"
            : stop.group("service") + " " + (stop.group().contains("일시") ? "일시 " : "") + stop.group(2);
        return new ServiceInterruptionNotice(event + " 안내 "
            + draft.group("channel") + " 초안 작성", List.copyOf(constraints), represented);
    }

    private static MatchResult firstMatch(Pattern pattern, List<String> sentences) {
        return sentences.stream().map(pattern::matcher).filter(matcher -> matcher.matches()).findFirst()
            .map(matcher -> matcher.toMatchResult()).orElse(null);
    }
}
