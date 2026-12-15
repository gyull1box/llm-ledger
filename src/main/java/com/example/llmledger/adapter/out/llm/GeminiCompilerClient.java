package com.example.llmledger.adapter.out.llm;

import com.example.llmledger.application.port.CompilerClient;
import com.example.llmledger.domain.preflight.PromptCompilation.Compilation;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
public final class GeminiCompilerClient implements CompilerClient {
    private static final List<String> FIELDS = List.of("status", "detected_intent", "applied_rules",
        "clarification_questions", "optimized_prompt");
    private static final Map<String, Object> STRINGS = Map.of("type", "array", "items", Map.of("type", "string"));
    private static final Map<String, Object> CONFIG = Map.of(
        "responseMimeType", "application/json",
        "responseJsonSchema", Map.of("type", "object", "required", FIELDS, "additionalProperties", false,
            "properties", Map.of(
                "status", Map.of("type", "string", "enum", List.of("NEED_CLARIFICATION", "COMPLETED")),
                "detected_intent", Map.of("type", "string"),
                "applied_rules", STRINGS, "clarification_questions", STRINGS,
                "optimized_prompt", Map.of("type", List.of("string", "null")))));
    private final JsonMapper json = JsonMapper.builder()
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
        .build();
    private final WebClient client;
    private final URI endpoint;
    private final Duration timeout;
    private final String key;
    private final String instruction;

    @Autowired
    public GeminiCompilerClient(@Value("${gemini.api.key:}") String key, @Value("${gemini.api.url}") URI endpoint,
                                @Value("${gemini.api.timeout}") Duration timeout) throws IOException {
        this(key, endpoint, timeout, WebClient.builder().build());
        if (!"https".equals(endpoint.getScheme()) || !"generativelanguage.googleapis.com".equals(endpoint.getHost())
                || endpoint.getUserInfo() != null || endpoint.getQuery() != null || endpoint.getFragment() != null
                || endpoint.getPort() != -1 && endpoint.getPort() != 443) {
            throw new IllegalArgumentException("Invalid Gemini compiler endpoint");
        }
    }

    GeminiCompilerClient(String key, URI endpoint, Duration timeout, WebClient client) throws IOException {
        this.key = key.strip();
        this.endpoint = endpoint;
        this.timeout = timeout;
        this.client = client;
        instruction = new ClassPathResource("prompts/compiler-v3.txt").getContentAsString(StandardCharsets.UTF_8);
        if (instruction.isBlank()) throw new IllegalStateException("Missing compiler instructions");
    }

    @Override
    public Mono<Compilation> compile(String masked) {
        if (key.isBlank()) return Mono.empty();
        var body = Map.of("systemInstruction", Map.of("parts", List.of(Map.of("text", instruction))),
            "contents", List.of(Map.of("role", "user", "parts", List.of(Map.of("text", masked)))),
            "generationConfig", CONFIG);
        return client.post().uri(endpoint).header("x-goog-api-key", key)
            .contentType(MediaType.APPLICATION_JSON).bodyValue(body)
            .exchangeToMono(response -> response.statusCode().is2xxSuccessful()
                ? response.bodyToMono(JsonNode.class)
                : response.releaseBody().then(Mono.error(invalidResponse())))
            .switchIfEmpty(Mono.error(GeminiCompilerClient::invalidResponse))
            .map(this::parse).timeout(timeout);
    }

    private Compilation parse(JsonNode envelope) {
        var candidate = envelope.path("candidates").path(0);
        if (candidate.has("finishReason") && !"STOP".equals(candidate.path("finishReason").asString("")))
            throw invalidResponse();
        var text = new StringBuilder();
        for (var part : candidate.path("content").path("parts")) {
            if (!part.path("thought").asBoolean(false) && part.path("text").isString())
                text.append(part.get("text").asString());
        }
        JsonNode obj = json.readTree(text.toString());
        if (!obj.isObject() || obj.size() != FIELDS.size() || !FIELDS.stream().allMatch(obj::has)
                || !obj.get("status").isString() || !obj.get("detected_intent").isString()
                || obj.get("detected_intent").asString().isBlank() || obj.get("detected_intent").asString().lines().count() != 1
                || !strings(obj.get("applied_rules")) || !strings(obj.get("clarification_questions"))) throw invalidResponse();
        var rules = obj.get("applied_rules");
        var questions = obj.get("clarification_questions");
        var prompt = obj.get("optimized_prompt");
        if (rules.isEmpty() || questions.size() > 2) throw invalidResponse();
        String mode = rules.get(0).asString();
        boolean valid = switch (obj.get("status").asString()) {
            case "NEED_CLARIFICATION" -> mode.equals("MODE_1") && !questions.isEmpty() && prompt.isNull();
            case "COMPLETED" -> Set.of("MODE_2", "MODE_3").contains(mode) && questions.isEmpty()
                && prompt.isString() && !prompt.asString().isBlank() && prompt.asString().length() <= 8192;
            default -> false;
        };
        if (!valid) throw invalidResponse();
        var result = json.treeToValue(obj, Compilation.class);
        if (result.prompt() == null) return result;
        return new Compilation(result.status(), result.intent(), result.rules(), result.questions(),
            normalizeLayout(result.prompt()));
    }

    // Some responses escape JSON newlines twice. Decode only Markdown layout, never arbitrary user data.
    private static final String HEADING = "# (?:Role|Context|Task|Constraints|Input Data)";
    private static final String BREAKS = "(?:(?:\\\\r)?\\\\n)+";
    private static final Pattern LAYOUT = Pattern.compile(
        "```[\\s\\S]*?(?:```|\\z)|`[^`\\r\\n]*`"
        + "|(?<heading>" + HEADING + ")(?<after>" + BREAKS + "|\\R)"
        + "|(?<!\\\\)" + BREAKS + "(?=" + HEADING + "\\b|[-*+] |\\d+[.)] )");

    private static String normalizeLayout(String prompt) {
        if (!prompt.contains("\\n")) return prompt;
        var match = LAYOUT.matcher(prompt);
        var out = new StringBuilder();
        int start = 0;
        while (match.find()) {
            if (match.group().startsWith("`")) continue;
            out.append(prompt, start, match.start());
            String heading = match.group("heading");
            if (heading != null) out.append(heading);
            String breaks = heading == null ? match.group() : match.group("after");
            out.append(breaks.replace("\\r\\n", "\n").replace("\\n", "\n"));
            start = match.end();
            if ("# Input Data".equals(heading)) break;
        }
        return out.append(prompt, start, prompt.length()).toString();
    }

    private static boolean strings(JsonNode array) {
        if (!array.isArray()) return false;
        for (var value : array) if (!value.isString() || value.asString().isBlank()) return false;
        return true;
    }

    private static IllegalArgumentException invalidResponse() {
        return new IllegalArgumentException("Invalid compiler response");
    }
}
