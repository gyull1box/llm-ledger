package com.example.llmledger.domain.preflight;

public enum FeedbackType {
    BOILERPLATE_REMOVED,
    REDUNDANCY_DETECTED,
    SIMILAR_HISTORY_WARNING,
    BROAD_REQUEST,
    MISSING_CONSTRAINTS,
    CONTEXT_REORDERED,
    PII_MASKED_WARNING
}

