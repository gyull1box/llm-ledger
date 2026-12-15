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

    // Roles must be unambiguous. Keep unknown charges, nested data and explicit business rules intact.
    private static String field(JsonNode node, String names) {
        var candidates = node.propertyNames().stream().filter(name ->
            name.replaceAll("[_-]", "").toLowerCase(java.util.Locale.ROOT).matches(names)).toList();
        return candidates.size() == 1 ? candidates.getFirst() : null;
    }

    private static boolean extra(JsonNode node, String... used) {
        var known = java.util.List.of(used);
        return node.propertyNames().stream().anyMatch(name -> !known.contains(name)
            && !name.matches("(?i)(?:order|item|line)?_?id|status"));
    }

    static boolean matches(String text) {
        int start = text.indexOf('{');
        return start > 0 && QUESTION.matcher(text.substring(0, start)).find();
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
            var order = root.path("data").isObject() ? root.path("data") : root;
            if (root != order && extra(root, "data")) return Optional.empty();
            String rows = field(order, "items|lines|lineitems|products|entries|details");
            String deduction = field(order, "discount|discountamount|rebate|couponamount");
            String total = field(order, "totalamount|total|grandtotal|netamount|payableamount");
            if (rows == null || deduction == null || total == null || extra(order, rows, deduction, total)
                    || !order.path(deduction).isNumber() || !order.path(total).isNumber()
                    || !order.path(rows).isArray() || order.path(rows).isEmpty()
                    || request.matches("(?s).*(?:[=+*/]|공식|세금|배송비|포함|기준|세액|반올림|절사|수수료).*")
                    || PreflightPolicy.rule("prompt.protected-token").matcher(
                        source.replaceAll("\"<ORDER_ID_\\d+>\"", "null")).find()) return Optional.empty();
            var items = order.path(rows);
            String price = field(items.get(0), "price|unitprice|unitcost|rate");
            String quantity = field(items.get(0), "qty|quantity|count|units");
            if (price == null || quantity == null) return Optional.empty();
            var amounts = JSON.createObjectNode();
            var projected = amounts.putArray(rows);
            for (JsonNode item : items) {
                if (!item.path(price).isNumber() || !item.path(quantity).isNumber() || extra(item, price, quantity)) {
                    return Optional.empty();
                }
                var row = projected.addObject();
                row.set(price, item.get(price));
                row.set(quantity, item.get(quantity));
            }
            amounts.set(deduction, order.get(deduction));
            amounts.set(total, order.get(total));
            return Optional.of("""
                %s
                * **검증 규칙 후보:** %s = 합계(%s의 %s * %s) - %s (할인액이 정액인 경우에만 적용)
                * **입력 데이터:** %s
                * **출력:** 불일치 항목과 차액 1줄 요약 및 추정 원인 2가지 이내 제시
                """.formatted(PromptDetails.requirement(request.replace("`", "").strip()), total, rows,
                    price, quantity, deduction, JSON.writeValueAsString(amounts)).strip());
        } catch (JacksonException invalid) {
            return Optional.empty();
        }
    }
}
