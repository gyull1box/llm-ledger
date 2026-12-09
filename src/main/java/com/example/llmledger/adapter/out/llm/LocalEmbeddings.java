package com.example.llmledger.adapter.out.llm;

import com.example.llmledger.application.port.PromptEmbeddings;
import java.time.Duration;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

@Component
public final class LocalEmbeddings implements PromptEmbeddings {
    public static final String HASH_MODEL = "local-word-hash-v1";
    private static final int DIMENSIONS = 1536;
    private static final Pattern WORDS = Pattern.compile("[\\p{L}\\p{N}]+");
    private final String provider;
    private final String model;
    private final WebClient ollama;

    public LocalEmbeddings(@Value("${gateway.embedding.provider}") String provider,
                           @Value("${gateway.embedding.ollama-model}") String model,
                           @Value("${spring.ai.ollama.base-url}") String url) {
        if (!provider.equals("ollama") && !provider.equals("hash")) {
            throw new IllegalArgumentException("Unknown embedding provider: " + provider);
        }
        this.provider = provider;
        this.model = model;
        this.ollama = WebClient.builder().baseUrl(url).build();
    }

    @Override
    public String modelId() {
        return provider.equals("ollama") ? "ollama:" + model + ":padded-v1" : HASH_MODEL;
    }

    @Override
    public Mono<String> vector(String prompt) {
        Mono<float[]> values = provider.equals("ollama")
            ? ollama.post().uri("/api/embed").bodyValue(Map.of("model", model, "input", prompt))
                .retrieve().bodyToMono(EmbeddingResponse.class)
                .map(response -> response.embeddings()[0])
                .timeout(Duration.ofSeconds(3))
            : Mono.fromSupplier(() -> wordVector(prompt));
        return values.map(vector -> {
            if (vector.length == 0 || vector.length > DIMENSIONS) {
                throw new IllegalArgumentException("Unsupported embedding dimensions: " + vector.length);
            }
            var padded = Arrays.copyOf(vector, DIMENSIONS);
            return Arrays.toString(padded);
        });
    }

    public static String hashVector(String prompt) {
        return Arrays.toString(wordVector(prompt));
    }

    private static float[] wordVector(String prompt) {
        var vector = new float[DIMENSIONS];
        var words = WORDS.matcher(prompt.toLowerCase(Locale.ROOT));
        boolean matched = false;
        while (words.find()) {
            vector[Math.floorMod(words.group().hashCode(), DIMENSIONS)]++;
            matched = true;
        }
        if (!matched) {
            vector[Math.floorMod(prompt.hashCode(), DIMENSIONS)] = 1;
        }
        return vector;
    }

    private record EmbeddingResponse(float[][] embeddings) {}
}
