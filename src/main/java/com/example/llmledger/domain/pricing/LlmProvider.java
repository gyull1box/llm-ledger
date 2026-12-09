package com.example.llmledger.domain.pricing;

public enum LlmProvider {
    OPENAI,
    ANTHROPIC,
    GEMINI;

    public String code() {
        return switch (this) {
            case OPENAI -> "openai";
            case ANTHROPIC -> "anthropic";
            case GEMINI -> "gemini";
        };
    }
}

