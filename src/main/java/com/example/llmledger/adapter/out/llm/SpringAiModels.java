package com.example.llmledger.adapter.out.llm;

import com.example.llmledger.application.gateway.ModelRouter.ModelUnavailable;
import com.example.llmledger.application.gateway.ChatInput;
import com.example.llmledger.application.gateway.StreamingSettlement.Chunk;
import com.example.llmledger.application.port.ModelStreams;
import com.example.llmledger.domain.settlement.Settlement.Pricing;
import com.openai.errors.OpenAIServiceException;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.ollama.OllamaChatModel;
import org.springframework.ai.ollama.api.OllamaApi;
import org.springframework.ai.ollama.api.OllamaChatOptions;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.tokenizer.JTokkitTokenCountEstimator;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;

@Component
public final class SpringAiModels implements ModelStreams {
    private final ChatModel primary;
    private final ChatModel fallback;
    private final boolean ollamaFallback;
    private final Pricing primaryPricing;
    private final Pricing fallbackPricing;
    private final JTokkitTokenCountEstimator tokenizer = new JTokkitTokenCountEstimator();

    public SpringAiModels(
            @Value("${spring.ai.openai.base-url}") String primaryUrl,
            @Value("${spring.ai.openai.api-key}") String primaryKey,
            @Value("${spring.ai.openai.chat.options.model}") String primaryModel,
            @Value("${gateway.fallback.provider}") String provider,
            @Value("${gateway.fallback.wiremock-url}") String fallbackUrl,
            @Value("${gateway.fallback.wiremock-model}") String fallbackModel,
            @Value("${spring.ai.ollama.base-url}") String ollamaUrl,
            @Value("${spring.ai.ollama.chat.options.model}") String ollamaModel) {
        primary = openAiCompatible(primaryUrl, primaryKey, primaryModel);
        primaryPricing = new Pricing(Pricing.Source.PRIMARY, "phase3-v1", primaryModel, 3);
        ollamaFallback = provider.equals("ollama");
        fallback = switch (provider) {
            case "ollama" -> OllamaChatModel.builder()
                .ollamaApi(OllamaApi.builder().baseUrl(ollamaUrl).build())
                .options(OllamaChatOptions.builder().model(ollamaModel).build())
                .build();
            case "wiremock" -> openAiCompatible(fallbackUrl, "wiremock-local", fallbackModel);
            default -> throw new IllegalArgumentException("Unknown fallback provider: " + provider);
        };
        fallbackPricing = new Pricing(Pricing.Source.FALLBACK, "phase3-v1",
            ollamaFallback ? ollamaModel : fallbackModel, 2);
    }

    @Override
    public Pricing primaryPricing() {
        return primaryPricing;
    }

    @Override
    public Pricing fallbackPricing() {
        return fallbackPricing;
    }

    @Override
    public Flux<Chunk> primary(ChatInput prompt, int maxTokens) {
        return stream(primary, openAiPrompt(prompt, maxTokens, primaryPricing.model()), maxTokens);
    }

    @Override
    public Flux<Chunk> fallback(ChatInput prompt, int maxTokens) {
        var request = ollamaFallback
            ? new Prompt(messages(prompt), OllamaChatOptions.builder().model(fallbackPricing.model()).numPredict(maxTokens).build())
            : openAiPrompt(prompt, maxTokens, fallbackPricing.model());
        return stream(fallback, request, maxTokens);
    }

    @Override
    public int count(String text) {
        return tokenizer.estimate(text);
    }

    private Flux<Chunk> stream(ChatModel model, Prompt request, int maxTokens) {
        return Flux.defer(() -> {
            var remaining = new AtomicInteger(maxTokens);
            return model.stream(request)
                .<Chunk>handle((response, sink) -> {
                    var result = response.getResult();
                    if (result != null && result.getOutput() != null) {
                        String text = result.getOutput().getText();
                        if (text != null && !text.isEmpty()) {
                            sink.next(new Chunk(text, count(text)));
                        }
                    }
                })
                .takeWhile(chunk -> remaining.addAndGet(-Math.toIntExact(chunk.tokens())) >= 0)
                .switchIfEmpty(Flux.error(new ModelUnavailable("Model produced no billable text", null)))
                .onErrorMap(SpringAiModels::isTransient,
                    error -> new ModelUnavailable("Model endpoint unavailable", error));
        });
    }

    private static boolean isTransient(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof OpenAIServiceException response) {
                return response.statusCode() == 429 || response.statusCode() >= 500;
            }
            if (cause instanceof IOException) {
                return true;
            }
        }
        return false;
    }

    private static ChatModel openAiCompatible(String url, String key, String model) {
        return OpenAiChatModel.builder().options(OpenAiChatOptions.builder()
            .baseUrl(url).apiKey(key).model(model).maxRetries(0).build()).build();
    }

    private static Prompt openAiPrompt(ChatInput prompt, int maxTokens, String model) {
        return new Prompt(messages(prompt), OpenAiChatOptions.builder().model(model).maxTokens(maxTokens).build());
    }

    private static List<Message> messages(ChatInput prompt) {
        return prompt.messages().stream().<Message>map(turn -> switch (turn.role()) {
            case "system" -> new SystemMessage(turn.content());
            case "user" -> new UserMessage(turn.content());
            case "assistant" -> new AssistantMessage(turn.content());
            default -> throw new IllegalArgumentException("Unsupported role " + turn.role());
        }).toList();
    }
}
