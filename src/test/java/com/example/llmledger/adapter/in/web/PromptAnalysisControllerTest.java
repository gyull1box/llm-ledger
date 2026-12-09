package com.example.llmledger.adapter.in.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.llmledger.application.gateway.PromptPreflight;
import com.example.llmledger.application.port.PromptHistory;
import com.example.llmledger.domain.preflight.FeedbackType;
import com.example.llmledger.domain.preflight.PromptQuote;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;

class PromptAnalysisControllerTest {
    private static final UUID USER = UUID.randomUUID();
    private final AtomicReference<PromptQuote> stored = new AtomicReference<>();

    @Test
    void compressesVerbosePromptAndReturnsStoredQuoteAndSimilarCacheId() {
        String background = "신규 정산 모듈을 배포하기 전에 배치 실행 시간, 작업 의존성과 데이터 불일치 가능성을 점검해야 합니다.";
        String prompt = "안녕하세요. " + (background + " ").repeat(4) + "검토 절차를 정리해 주세요. 감사합니다.";

        var quote = analyze(prompt, 1500, (user, input) -> {
            assertEquals(USER, user);
            assertEquals(prompt, input);
            return Mono.just(new PromptHistory.Match(42, 0.94));
        });

        assertEquals(prompt, quote.originalPrompt());
        assertTrue(quote.structuredOptimizedPrompt().contains(background));
        assertEquals(1, quote.structuredOptimizedPrompt().split(java.util.regex.Pattern.quote(background), -1).length - 1);
        assertFalse(quote.structuredOptimizedPrompt().contains("안녕하세요"));
        assertTrue(quote.estimate().savedInputTokens() > 0);
        assertTrue(quote.quality().after() > quote.quality().before());
        assertTrue(types(quote).containsAll(List.of(FeedbackType.BOILERPLATE_REMOVED, FeedbackType.REDUNDANCY_DETECTED)));
        var history = quote.feedback().stream().filter(item -> item.type() == FeedbackType.SIMILAR_HISTORY_WARNING)
            .findFirst().orElseThrow();
        assertEquals(42L, history.cacheId());
        assertEquals(0.94, history.similarity());
        assertEquals(quote, stored.get());
    }

    @Test
    void reordersChecklistAndLowersBudgetAfterApplyingConcreteLimit() {
        var quote = analyze("너무 길지 않게 해줘. 표로 정리해줘. 신규 고객 상담 AI 배포 체크리스트 만들어줘. "
            + "기존 검색 인덱스 작업과의 충돌을 확인해줘. 운영팀과 QA팀이 볼거야.",
            1500, (user, input) -> Mono.empty());

        assertTrue(types(quote).containsAll(List.of(FeedbackType.MISSING_CONSTRAINTS, FeedbackType.CONTEXT_REORDERED)));
        var prompt = quote.structuredOptimizedPrompt();
        int purpose = prompt.indexOf("### 1. 목적 및 대상");
        int constraints = prompt.indexOf("### 2. 핵심 제약사항");
        int format = prompt.indexOf("### 3. 출력 형식");
        assertTrue(purpose >= 0 && purpose < constraints && constraints < format);
        assertTrue(prompt.substring(purpose, constraints).contains("QA팀"));
        assertTrue(prompt.substring(purpose, constraints).contains("신규 고객 상담 AI"));
        assertTrue(prompt.substring(constraints, format).contains("기존 검색 인덱스 작업과의 충돌"));
        assertTrue(prompt.substring(format).contains("핵심 10개 항목 이내"));
        assertEquals(800, quote.optimizedMaxTokens());
        assertTrue(quote.estimate().savedTokens() > 0);
    }

    @Test
    void reportsBroadRequestWithoutReducingBudget() {
        var quote = analyze("정리해줘. 알아서.", 1500, (user, input) -> Mono.empty());

        assertTrue(types(quote).containsAll(List.of(FeedbackType.BROAD_REQUEST, FeedbackType.MISSING_CONSTRAINTS)));
        assertEquals(1500, quote.optimizedMaxTokens());
        assertEquals(0, quote.estimate().savedTokens());
    }

    @Test
    void masksSensitiveDataBeforeHistoryLookupAndHidesTheInternalFingerprint() {
        String masked = "연락처 <PHONE_1>, 메일 <EMAIL_1>";
        var quote = analyze("연락처 010-1234-5678, 메일 pii-test@example.com", 1500, (user, input) -> {
            assertEquals(masked, input);
            return Mono.empty();
        });

        assertEquals(masked, quote.maskedPromptPreview());
        assertEquals(masked, quote.originalPrompt());
        assertTrue(types(quote).contains(FeedbackType.PII_MASKED_WARNING));
        assertNull(quote.originalPromptFingerprint());
        assertNotNull(stored.get().originalPromptFingerprint());
    }
    @Test
    void rejectsInvalidRequestsWithoutLookingUpHistoryOrSavingQuotes() {
        client((user, input) -> Mono.error(new AssertionError("History should not be called")))
            .post().uri("/v1/chat/analyze").header("X-User-Id", USER.toString())
            .contentType(MediaType.APPLICATION_JSON)
            .bodyValue(Map.of("prompt", " ", "max_tokens", 1500))
            .exchange().expectStatus().isBadRequest();
        assertNull(stored.get());
    }

    private PromptQuote analyze(String prompt, int maxTokens, PromptHistory history) {
        var quote = client(history).post().uri("/v1/chat/analyze").header("X-User-Id", USER.toString())
            .contentType(MediaType.APPLICATION_JSON)
            .bodyValue(Map.of("prompt", prompt, "max_tokens", maxTokens))
            .exchange().expectStatus().isOk().expectBody(PromptQuote.class).returnResult().getResponseBody();
        assertNotNull(quote);
        return quote;
    }

    private WebTestClient client(PromptHistory history) {
        var preflight = new PromptPreflight(history, (user, quote) -> {
            assertEquals(USER, user);
            return Mono.fromRunnable(() -> stored.set(quote));
        });
        return WebTestClient.bindToController(new PromptAnalysisController(preflight)).build();
    }

    private static List<FeedbackType> types(PromptQuote quote) {
        return quote.feedback().stream().map(PromptQuote.Feedback::type).toList();
    }
}
