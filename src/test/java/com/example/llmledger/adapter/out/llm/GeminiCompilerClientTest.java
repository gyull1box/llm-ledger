package com.example.llmledger.adapter.out.llm;

import com.example.llmledger.application.gateway.ModelPricingProperties;
import com.example.llmledger.application.gateway.ModelPricingRegistry;
import com.example.llmledger.application.gateway.ModelQuotePlanner;
import com.example.llmledger.application.gateway.PromptPreflight;
import com.example.llmledger.domain.preflight.FeedbackType;
import com.example.llmledger.domain.preflight.PromptCompilation;
import com.example.llmledger.domain.preflight.PromptCompilation.Compilation;
import com.example.llmledger.domain.preflight.PromptQuote;
import com.example.llmledger.domain.pricing.LlmProvider;
import com.example.llmledger.domain.pricing.ModelTariff;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

class GeminiCompilerClientTest {
    private final JsonMapper json = JsonMapper.builder().build();
    private final AtomicReference<String> request = new AtomicReference<>();
    private final AtomicReference<String> key = new AtomicReference<>();
    private final AtomicInteger calls = new AtomicInteger();
    private volatile String reply;
    private volatile int status = 200;
    private HttpServer server;
    private URI url;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1beta/models/gemini-2.5-flash:generateContent", exchange -> {
            try (exchange) {
                calls.incrementAndGet();
                key.set(exchange.getRequestHeaders().getFirst("x-goog-api-key"));
                request.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                byte[] body = reply.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(status, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        url = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1beta/models/gemini-2.5-flash:generateContent");
    }

    @AfterEach
    void stop() { server.stop(0); }

    private String envelope(String text) {
        return json.writeValueAsString(Map.of("candidates", List.of(Map.of("finishReason", "STOP",
            "content", Map.of("parts", List.of(Map.of("text", text)))))));
    }

    private GeminiCompilerClient client() throws IOException {
        return new GeminiCompilerClient("fixture-key", url, Duration.ofSeconds(4), WebClient.create());
    }

    private Mono<PromptQuote> analyze(GeminiCompilerClient model, String prompt, int budget) {
        var registry = new ModelPricingRegistry(new ModelPricingProperties("test", List.of(
            new ModelTariff("gpt-4o", LlmProvider.OPENAI, 2500, 10000, 1250))));
        var preflight = new PromptPreflight((user, masked) -> Mono.empty(), (user, quote) -> Mono.empty(),
            new ModelQuotePlanner(registry, model));
        return preflight.analyze(UUID.randomUUID(), prompt, budget, "gpt-4o", true);
    }

    @Test
    void sendsOnlyMaskedUserDataAndReturnsTheExactGeminiPlanAndIntent() throws Exception {
        String raw = "자료 만들어줘.\n담당자명: 김예시, 02-000-0000, fixture@example.org, 10.0.1.2\n비밀번호: test-secret-21";
        String result = "# Role\n운영 교육 담당자\n\n# Task\n교육 일정표 작성\n\n# Constraints\n- 서론·결론 생략\n"
            + "- 항목별 한 줄 불릿 구성\n\n# Input Data\n[PII_NAME] [PII_PHONE] [PII_EMAIL] [REDACTED_INFRA] [REDACTED_SECRET]";
        var compiled = new Compilation("COMPLETED", "운영 교육 일정 전달", List.of("MODE_2", "마스킹 유지", "항목별 제한"), List.of(), result);
        reply = envelope(json.writeValueAsString(compiled));
        StepVerifier.create(analyze(client(), raw, 1000)).assertNext(quote -> {
            assertEquals(compiled, PromptCompilation.compile(quote));
            assertEquals(result, quote.structuredOptimizedPrompt());
            assertTrue(quote.estimate().savedInputTokens() < 0);
            assertEquals(300, quote.optimizedMaxTokens());
            assertTrue(quote.costComparison().options().getLast().savedCredits() > 0);
        }).verifyComplete();
        assertEquals(1, calls.get());
        assertEquals("fixture-key", key.get());
        var body = json.readTree(request.get());
        assertEquals(new ClassPathResource("prompts/compiler-v3.txt").getContentAsString(StandardCharsets.UTF_8),
            body.at("/systemInstruction/parts/0/text").asString());
        assertEquals("application/json", body.at("/generationConfig/responseMimeType").asString());
        assertEquals(5, body.at("/generationConfig/responseJsonSchema/required").size());
        String user = body.at("/contents/0/parts/0/text").asString();
        for (var tag : List.of("[PII_NAME]", "[PII_PHONE]", "[PII_EMAIL]", "[REDACTED_INFRA]", "[REDACTED_SECRET]"))
            assertTrue(user.contains(tag), tag);
        for (var secret : List.of("fixture-key", "김예시", "02-000-0000", "fixture@example.org", "10.0.1.2", "test-secret-21"))
            assertFalse(request.get().contains(secret));
    }

    @Test
    void repairsDoubleEscapedLayoutBeforeQuotingWithoutUnescapingCodeOrPaths() throws Exception {
        String code = "```java\nString separator = \"\\n- \";\n```";
        String plan = "# Role\\r\\n문서 편집자\\n\\n# Task\\nC:\\new\\notes 경로 검토"
            + "\\n\\n# Constraints\\n- `\\n- ` 표기 유지\\n- 한 줄 요약"
            + "\\n\\n# Input Data\\n" + code + "\n원문\\n- 항목";
        String expected = "# Role\n문서 편집자\n\n# Task\nC:\\new\\notes 경로 검토"
            + "\n\n# Constraints\n- `\\n- ` 표기 유지\n- 한 줄 요약"
            + "\n\n# Input Data\n" + code + "\n원문\\n- 항목";
        reply = envelope(json.writeValueAsString(new Compilation("COMPLETED", "경로 검토",
            List.of("MODE_2"), List.of(), plan)));
        StepVerifier.create(analyze(client(), "경로를 검토해 줘", 800)).assertNext(quote -> {
            assertEquals(expected, quote.structuredOptimizedPrompt());
            assertEquals(expected, PromptCompilation.compile(quote).prompt());
            assertEquals(new org.springframework.ai.tokenizer.JTokkitTokenCountEstimator().estimate(expected),
                quote.estimate().optimizedInputTokens());
        }).verifyComplete();
    }

    @Test
    void forwardsQuestionsEvenWhenLocalRulesWouldAcceptTheTask() throws Exception {
        var result = new Compilation("NEED_CLARIFICATION", "설명 범위 확인", List.of("MODE_1", "대상 확인"),
            List.of("어떤 독자에게 설명할까요?"), null);
        reply = envelope(json.writeValueAsString(result));
        StepVerifier.create(analyze(client(), "지열 발전을 설명해줘", 800)).assertNext(quote -> {
            assertEquals(result, PromptCompilation.compile(quote));
            assertEquals(0, quote.estimate().savedTokens());
            assertTrue(quote.costComparison().options().stream().allMatch(o -> o.savedCredits() == 0));
        }).verifyComplete();
    }

    @Test
    void budgetRejectionDoesNotCallALocalAssembler() throws Exception {
        var result = new Compilation("COMPLETED", "항목 비교", List.of("MODE_2"), List.of(),
            "# Role\n평가 담당자\n# Task\n항목 비교\n# Constraints\n- 항목별 한 줄 이내");
        reply = envelope(json.writeValueAsString(result));
        StepVerifier.create(analyze(client(), "재질 비교해줘", 50)).assertNext(quote -> {
            assertTrue(quote.feedback().stream().anyMatch(f -> f.type() == FeedbackType.COST_GUARD));
            assertTrue(quote.feedback().stream().anyMatch(f -> f.message().equals("GEMINI")));
            assertNull(PromptCompilation.compile(quote).prompt());
        }).verifyComplete();
    }

    @ParameterizedTest
    @ValueSource(ints = {429, 503, 403, 200})
    void providerErrorsAndBadPayloadsFallBackWithoutDisclosingTheBody(int code) throws Exception {
        status = code;
        reply = envelope("unsafe diagnostic text");
        StepVerifier.create(analyze(client(), "풍력 터빈의 구조를 설명해 줘", 800))
            .assertNext(GeminiCompilerClientTest::assertLocal).verifyComplete();
        assertEquals(1, calls.get());
    }

    @Test
    void timeoutAndUnconfiguredKeyDoNotRequireNetwork() throws Exception {
        var stalled = WebClient.builder().exchangeFunction(req -> Mono.never()).build();
        for (String credential : List.of("", "fixture-key")) {
            var client = new GeminiCompilerClient(credential, url, Duration.ofMillis(40), stalled);
            StepVerifier.create(analyze(client, "풍력 터빈의 구조를 설명해 줘", 800))
                .assertNext(GeminiCompilerClientTest::assertLocal).expectComplete().verify(Duration.ofSeconds(3));
        }
        assertEquals(0, calls.get());
    }

    private static void assertLocal(PromptQuote quote) {
        var result = PromptCompilation.compile(quote);
        assertTrue(quote.feedback().stream().anyMatch(f -> f.message().equals("LOCAL_FALLBACK")));
        assertEquals("MODE_2", result.rules().getFirst());
        assertTrue(result.prompt().contains("풍력 터빈"));
        assertFalse(quote.toString().contains("unsafe diagnostic"));
    }
}
