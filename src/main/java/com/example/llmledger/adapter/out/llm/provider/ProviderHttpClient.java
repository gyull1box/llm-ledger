package com.example.llmledger.adapter.out.llm.provider;

import com.example.llmledger.domain.pricing.LlmProvider;
import org.springframework.web.reactive.function.client.WebClient;

final class ProviderHttpClient {
    private ProviderHttpClient() {}

    static WebClient.Builder builder(LlmProvider provider, String localUrl, boolean live, String apiKey) {
        var builder = WebClient.builder();
        if (provider == LlmProvider.ANTHROPIC) {
            builder.defaultHeader("anthropic-version", "2023-06-01");
        }
        if (!live) {
            return builder.baseUrl(localUrl);
        }
        if (apiKey == null || apiKey.isBlank() || apiKey.chars().anyMatch(Character::isWhitespace)) {
            throw new IllegalArgumentException("Missing or invalid API key for " + provider.code());
        }
        return switch (provider) {
            case OPENAI -> builder.baseUrl("https://api.openai.com")
                .defaultHeaders(headers -> headers.setBearerAuth(apiKey));
            case ANTHROPIC -> builder.baseUrl("https://api.anthropic.com").defaultHeader("x-api-key", apiKey);
            case GEMINI -> builder.baseUrl("https://generativelanguage.googleapis.com")
                .defaultHeader("x-goog-api-key", apiKey);
        };
    }
}