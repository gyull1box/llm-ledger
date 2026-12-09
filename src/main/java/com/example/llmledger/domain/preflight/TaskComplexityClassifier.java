package com.example.llmledger.domain.preflight;

import java.util.regex.Pattern;

public final class TaskComplexityClassifier {
    private static final Pattern COMPLEX = Pattern.compile(
        "(?iu)아키텍처|시스템 설계|코드 리뷰|수식|정합성|architecture|system design|code review|distributed system|prove|equation|\\$[^$]+\\$");
    private static final Pattern ROUTINE = Pattern.compile("(?iu)요약|번역|포맷 변환|정리|summari[sz]|translat|reformat|convert");

    public TaskComplexity classify(String prompt, int estimatedTokens) {
        if (estimatedTokens >= 750 || prompt.contains("```")
                || COMPLEX.matcher(prompt).find()) {
            return TaskComplexity.HIGH;
        }
        if (estimatedTokens <= 300 && ROUTINE.matcher(prompt).find()) {
            return TaskComplexity.LOW;
        }
        return TaskComplexity.MEDIUM;
    }
}

