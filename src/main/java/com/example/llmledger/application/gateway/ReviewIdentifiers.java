package com.example.llmledger.application.gateway;

import java.util.function.BiFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Additional identifiers that must not enter preflight, including schema names in SQL input. */
final class ReviewIdentifiers {
    private static final String IDENT = "[A-Za-z_][A-Za-z0-9_$]*(?:\\.[A-Za-z_][A-Za-z0-9_$]*)*";
    private static final String QUOTED = "[\u0060\"]?" + IDENT + "[\u0060\"]?";
    private static final String FIELD = "(?:주문|거래|예약|접수|배송|고객|결제)\\h*(?:번호|아이디|ID)|(?:order|customer|transaction)[_-]?id|식별\\h*코드";
    private static final Pattern ID = Pattern.compile(
        "(?<![<a-z0-9_])(?:" + FIELD + ")[\"']?(?:은|는|이|가)?[\\h:：=\"'\u0060]*(?<value>[a-z0-9_-]{2,128})(?![a-z0-9_>-])",
        Pattern.CASE_INSENSITIVE);
    private static final Pattern DATABASE = Pattern.compile(
        "(?i)(?<![\\w<])(?:db|데이터베이스|database)(?:[_ -]?(?:명|이름|name)(?:은|는|이|가)?[\\h:：=]+|\\h*[:：=]\\h*)"
            + "[\"'\u0060]?(?<name>[a-z_][a-z0-9_$-]{0,127})(?![a-z0-9_$-]|://)");
    private static final Pattern PATH = Pattern.compile(
        "(?i)(?:(?:서버|파일|로그|설정|저장)\\h*경로(?:는|가)?[\\h:=]*[\"'\u0060]*(?<path>(?:/|[a-z]:[\\\\/])[^\\s<>\"'\u0060,;]+)"
        + "|(?<![\\w:/])(?<unix>/(?:var|etc|home|root|opt|srv|usr|mnt|app|data|tmp)/[a-z0-9._/-]+)"
        + "|(?<windows>[a-z]:\\\\[a-z0-9._\\\\-]+))");
    private static final Pattern SCHEMA = Pattern.compile(
        "(?i)(?<label>테이블|컬럼|칼럼|열\\s*이름|\\btables?\\b|\\bcolumns?\\b)(?:명|\\h*이름)?(?:은|는|이|가)?[\\h:=：]+"
        + "(?<names>" + QUOTED + "(?:(?:\\h*[,，]\\h*|(?:과|와|이랑|랑|및|하고|\\h+및)\\h+)" + QUOTED + ")*)");
    private static final Pattern SQL = Pattern.compile("(?is)\\b(?:select\\b.{1,8000}?\\bfrom|insert\\s+into|update\\s+\\S+\\s+set|delete\\s+from)\\b");
    private static final Pattern WORD = Pattern.compile("(?<![\\w$])" + IDENT + "(?![\\w$])");
    private static final Pattern KEYWORD = Pattern.compile("(?i)select|distinct|as|from|join|inner|outer|left|right|cross|full|on|where|and|or|not|is|null|in|between|like|group|by|order|asc|desc|having|limit|offset|case|when|then|else|end|true|false|insert|into|values|update|set|delete|returning|with|union|all|count|sum|avg|min|max");
    private static final Pattern RELATION = Pattern.compile("(?i)from|join|into|update");
    private static final Pattern TOKEN = Pattern.compile("<[A-Z_]+_\\d+>|\\[(?:REDACTED|PII)_[A-Z0-9_]+]|" + WORD.pattern());
    private static final Pattern SQL_END = Pattern.compile(";|\u0060\u0060\u0060|\\n\\h*\\n");

    private ReviewIdentifiers() {}

    static String mask(String input, BiFunction<String, String, String> token) {
        String value = ID.matcher(input).replaceAll(hit -> {
            String id = hit.group("value");
            String type = hit.group().startsWith("식별") ? "UNKNOWN" : "ORDER_ID";
            String label = hit.group().substring(0, hit.start("value") - hit.start());
            String masked = token.apply(type, id);
            if (label.matches(".*\"\\h*:\\h*")) masked = "\"" + masked + "\"";
            return Matcher.quoteReplacement(label + masked);
        });
        value = DATABASE.matcher(value).replaceAll(hit -> Matcher.quoteReplacement(
            hit.group().substring(0, hit.start("name") - hit.start()) + token.apply("DATABASE", hit.group("name"))));
        value = PATH.matcher(value).replaceAll(hit -> {
            int start = Math.max(hit.start("path"), Math.max(hit.start("unix"), hit.start("windows"))) - hit.start();
            return Matcher.quoteReplacement(hit.group().substring(0, start) + token.apply("PATH", hit.group().substring(start)));
        });
        value = SCHEMA.matcher(value).replaceAll(hit -> {
            String type = hit.group("label").matches("(?i)테이블|tables?") ? "TABLE" : "COLUMN";
            String names = WORD.matcher(hit.group("names")).replaceAll(word -> token.apply(type, word.group()));
            return Matcher.quoteReplacement(hit.group().substring(0, hit.start("names") - hit.start()) + names);
        });
        var sql = SQL.matcher(value);
        var end = SQL_END.matcher(value);
        var masked = new StringBuilder();
        int offset = 0;
        while (sql.find(offset)) {
            masked.append(value, offset, sql.start());
            offset = end.find(sql.end()) ? end.end() : value.length();
            masked.append(maskSql(value.substring(sql.start(), offset), token));
        }
        return masked.append(value, offset, value.length()).toString();
    }

    private static String maskSql(String value, BiFunction<String, String, String> token) {
        var matcher = TOKEN.matcher(value);
        var result = new StringBuilder();
        boolean relation = false;
        while (matcher.find()) {
            String word = matcher.group();
            if (word.startsWith("<") || word.startsWith("[")) continue;
            if (KEYWORD.matcher(word).matches()) {
                relation = RELATION.matcher(word).matches();
                continue;
            }
            matcher.appendReplacement(result, Matcher.quoteReplacement(token.apply(relation ? "TABLE" : "COLUMN", word)));
            relation = false;
        }
        return matcher.appendTail(result).toString();
    }
}
