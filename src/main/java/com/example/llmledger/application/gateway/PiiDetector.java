package com.example.llmledger.application.gateway;

import java.util.regex.Pattern;

final class PiiDetector {
    static final Pattern PLACEHOLDER = Pattern.compile("<(?:PHONE|EMAIL|RRN|ACCOUNT|API_KEY)_[0-9]{1,9}>");
    static final int MAX_PLACEHOLDER_LENGTH = 19;

    // Specific formats precede the ambiguous bank account shape.
    static final Pattern SENSITIVE = Pattern.compile(
        "(?<APIKEY>(?<![\\w-])sk-[A-Za-z0-9_-]{8,})"
        + "|(?<EMAIL>(?<![A-Za-z0-9.!#$%&'*+/=?^\u0060{|}~-])[A-Za-z0-9.!#$%&'*+/=?^\u0060{|}~-]{1,64}@[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)+)"
        + "|(?<PHONE>(?<!\\d)010-\\d{4}-\\d{4}(?!\\d))"
        + "|(?<RRN>(?<!\\d)\\d{6}-[1-8]\\d{6}(?!\\d))"
        + "|(?<ACCOUNT>(?<!\\d)\\d{2,6}-\\d{2,6}-\\d{2,8}(?:-\\d{1,6})?(?!\\d))");

    // Java regex named groups do not permit underscores.
    static final String[] TYPES = {"APIKEY", "EMAIL", "PHONE", "RRN", "ACCOUNT"};

    private PiiDetector() {}
}