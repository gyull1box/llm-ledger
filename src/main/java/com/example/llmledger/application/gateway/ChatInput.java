package com.example.llmledger.application.gateway;

import java.util.List;

public record ChatInput(List<Turn> messages) {
    public ChatInput {
        messages = List.copyOf(messages);
    }

    public static ChatInput text(String prompt) {
        return new ChatInput(List.of(new Turn("user", prompt)));
    }

    public record Turn(String role, String content) {}
}
