package com.example.llmledger.domain.preflight;

import java.util.Optional;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

final class OrderAmountReview {
    private static final JsonMapper JSON = JsonMapper.builder()
        .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
        .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private static final Pattern QUESTION = Pattern.compile("정합성|불일치|금액.{0,12}(?:검증|확인|맞)|합계.{0,12}(?:검증|확인|맞)");
    // Accept an explicit omission after the last field, never an incomplete item array.
    private static final Pattern OMITTED_TAIL = Pattern.compile(
        ",\\s*(?:\\.{3}|…)\\s*\\(중략(?:\\s*\\d+\\s*줄)?\\)\\s*(?:\\.{3}|…)\\s*(?=\\}\\s*\\}?$)");

    private OrderAmountReview() {}

    static boolean matches(String text) {
        int start = text.indexOf('{');
        return start > 0 && text.contains("\"totalAmount\"") && QUESTION.matcher(text.substring(0, start)).find();
    }

    static Optional<String> format(String text) {
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (end <= start || !matches(text)) {
            return Optional.empty();
        }
        String request = text.substring(0, start).strip();
        if (request.contains("**검증 규칙") || request.matches("(?s).*(?:반드시|제외|유지|추가로|이내|금지|[0-9]+줄|<[A-Z_]+_\\d+>).*")
                || !text.substring(end + 1).strip().matches("`?[.?!]*")) {
            return Optional.empty();
        }
        String source = OMITTED_TAIL.matcher(text.substring(start, end + 1)).replaceFirst("");
        try {
            var root = JSON.readTree(source);
            var order = root.has("items") ? root : root.path("data");
            var items = order.path("items");
            if (!items.isArray() || items.isEmpty() || !order.path("discount").isNumber()
                    || !order.path("totalAmount").isNumber()) {
                return Optional.empty();
            }
            var amounts = JSON.createObjectNode();
            var projected = amounts.putArray("items");
            for (JsonNode item : items) {
                if (!item.path("price").isNumber() || !item.path("qty").isNumber()) {
                    return Optional.empty();
                }
                var row = projected.addObject();
                row.set("price", item.get("price"));
                row.set("qty", item.get("qty"));
            }
            amounts.set("discount", order.get("discount"));
            amounts.set("totalAmount", order.get("totalAmount"));
            return Optional.of("""
                아래 주문 정산 JSON 데이터에서 금액 계산 정합성 오류를 검증해 줘.
                * **검증 규칙:** `totalAmount`는 `(각 item의 price * qty 합계) - discount`와 일치해야 함
                * **입력 데이터:** `%s`
                * **출력:** 불일치하는 항목과 차액만 1줄로 요약하고, 원인 추론 2가지를 제시해 줘.
                """.formatted(JSON.writeValueAsString(amounts)).strip());
        } catch (JacksonException invalid) {
            return Optional.empty();
        }
    }
}
