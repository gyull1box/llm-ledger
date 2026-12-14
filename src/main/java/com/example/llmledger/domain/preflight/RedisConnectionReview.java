package com.example.llmledger.domain.preflight;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

final class RedisConnectionReview {
    private static final Pattern DISCONNECT = Pattern.compile(
        "(?i)\\bredis.{0,40}(?:연결|커넥션|접속).{0,24}(?:끊|종료|실패|불안정|타임아웃)");
    private static final Pattern PROPERTY = Pattern.compile(
        "(?i)(?:(?:spring\\.)?(?:data\\.)?redis\\.)?(?:lettuce\\.pool\\.)?"
            + "(timeout|connect-timeout|max-active|max-idle|min-idle|max-wait|port|database|host|password|user_email|email)"
            + "\\h*[:=]\\h*(\\S+?)\\h*(?:\\.{3}|…)?");
    private static final List<String> POOL = List.of("max-active", "max-idle", "min-idle");

    private RedisConnectionReview() {}

    static boolean matches(String text) {
        return DISCONNECT.matcher(text).find() && text.lines().anyMatch(line -> PROPERTY.matcher(line.strip()).matches());
    }

    static Optional<String> format(String text) {
        var lines = text.lines().map(String::strip).filter(line -> !line.isEmpty()).toList();
        if (lines.size() < 2 || !DISCONNECT.matcher(lines.getFirst()).find()) {
            return Optional.empty();
        }
        var settings = new LinkedHashMap<String, String>();
        var masked = new ArrayList<String>();
        for (String line : lines.subList(1, lines.size())) {
            var match = PROPERTY.matcher(line);
            if (!match.matches()) {
                return Optional.empty();
            }
            String key = match.group(1).toLowerCase(Locale.ROOT);
            String value = match.group(2);
            if (value.matches("<(?:HOST|PASSWORD|EMAIL)_\\d+>")) {
                masked.add(value);
            } else if (!value.matches("(?i)-?\\d+(?:\\.\\d+)?(?:ns|us|ms|s|m|h|d)?")
                    || settings.putIfAbsent(key, value) != null) {
                return Optional.empty();
            }
        }
        if (settings.isEmpty()) {
            return Optional.empty();
        }
        String summary = String.join(", ", settings.entrySet().stream()
            .map(entry -> setting(entry.getKey(), entry.getValue())).toList());
        var result = new ArrayList<String>();
        String question = lines.getFirst();
        var context = PreflightPolicy.rule("redis.environment").matcher(question);
        String environment = context.find() ? context.group() + "의 " : "";
        result.add(environment + "Redis 커넥션 간헐적 끊김 해결");
        if (!masked.isEmpty()) {
            String kind = masked.stream().anyMatch(token -> token.startsWith("<PASSWORD_"))
                ? "접속 정보와 비밀번호" : "민감정보";
            result.add("* **마스킹:** " + kind + " (" + String.join(", ", masked) + ")");
        }
        result.add("* **설정 요약:** " + summary);
        var missing = POOL.stream().filter(key -> !settings.containsKey(key))
            .map(key -> setting(key, PreflightPolicy.text("redis.pool." + key))).toList();
        if (!missing.isEmpty()) {
            result.add("* **미입력 풀 설정 예시:** " + String.join(", ", missing) + " (실제 설정 확인 필요)");
        }
        result.add("* **요청:** 커넥션 누수나 타임아웃을 유발할 수 있는 항목 점검 및 안정적인 운영 권장 설정값 제시");
        return Optional.of(String.join("\n", result));
    }

    private static String setting(String key, String value) {
        return "`" + (key.equals("max-active") ? "lettuce.pool." : "") + key + ": " + value + "`";
    }
}
