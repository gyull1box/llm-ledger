package com.example.llmledger.domain.preflight;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/** Configuration evidence is independent of the product and the order of the lines. */
final class RedisConnectionReview {
    private static final Pattern CONNECTION = Pattern.compile("(?:연결|커넥션|접속|통신|응답).{0,60}(?:끊|종료|실패|불안정|지연|타임아웃|초과)");
    private static final Pattern PROPERTY = Pattern.compile("([\\w.-]+)\\h*[:=]\\h*(\\S+?)\\h*(?:\\.{3}|…)?");
    private static final Pattern NUMBER = Pattern.compile("(?i)-?\\d+(?:\\.\\d+)?(?:ns|us|ms|s|m|h|d|kb|mb|gb|%)?|true|false");
    private static final String POOL = "spring.data.redis.lettuce.pool.";

    private RedisConnectionReview() {}

    static boolean matches(String text) {
        return CONNECTION.matcher(text).find() && text.lines().anyMatch(line -> PROPERTY.matcher(line.strip()).matches());
    }

    static Optional<String> format(String text) {
        if (!matches(text)) return Optional.empty();
        var facts = new ArrayList<String>();
        var settings = new LinkedHashMap<String, String>();
        var masked = new ArrayList<String>();
        boolean redisConfig = false;
        for (String line : text.lines().map(String::strip).filter(s -> !s.isBlank()).toList()) {
            var match = PROPERTY.matcher(line);
            if (!match.matches()) {
                for (String clause : line.split("(?<=[.!?])\\s+")) {
                    String condition = PromptDetails.requirement(clause);
                    if (!condition.isBlank()) facts.add(condition);
                }
                continue;
            }
            String key = match.group(1);
            String value = match.group(2);
            redisConfig |= key.toLowerCase(Locale.ROOT).startsWith("spring.data.redis.");
            if (PreflightPolicy.rule("prompt.protected-token").matcher(value).matches()) {
                masked.add(value);
            } else if (!NUMBER.matcher(value).matches() || settings.putIfAbsent(key, value) != null) {
                return Optional.empty();
            }
        }
        if (settings.isEmpty()) return Optional.empty();
        boolean pool = redisConfig && !text.toLowerCase(Locale.ROOT).contains("jedis")
            && !text.matches("(?s).*(?:예시|제외|금지|하지\\s*마|만\\s*검토).*");
        var result = new ArrayList<String>();
        result.add(String.join(" · ", facts).replaceAll("(?i)Redis\\s+연결", "Redis 커넥션"));
        if (!masked.isEmpty()) result.add("* **마스킹:** " + String.join(", ", masked));
        result.add("* **설정 요약:** " + String.join(", ", settings.entrySet().stream()
            .map(entry -> entry.getKey() + ": " + entry.getValue()).toList()));
        if (pool) {
            var missing = new ArrayList<String>();
            for (String key : List.of("max-active", "max-idle", "min-idle")) {
                String reference = PreflightPolicy.reference(POOL + key);
                if (reference != null && settings.keySet().stream().noneMatch(k -> k.equals(key) || k.endsWith("." + key))) {
                    missing.add("lettuce.pool." + key + ": " + reference);
                }
            }
            if (!missing.isEmpty()) result.add("* **참고 예시:** Spring Boot Lettuce 풀 사용 시 기본값 "
                + String.join(", ", missing) + " (실제 설정 확인 필요)");
        }
        result.add("* **요청:** " + (pool ? "커넥션 누수 및 타임아웃 가능성 점검과 운영 권장 설정값 제시"
            : "제공된 설정과 증상의 연관성, 판단 근거 및 검증 방법 제시"));
        return Optional.of(String.join("\n", result));
    }
}
