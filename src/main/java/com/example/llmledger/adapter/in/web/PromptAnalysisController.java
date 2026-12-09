package com.example.llmledger.adapter.in.web;

import com.example.llmledger.application.gateway.PromptPreflight;
import com.example.llmledger.domain.preflight.PromptQuote;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.UUID;
import java.util.concurrent.TimeoutException;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;

@RestController
public final class PromptAnalysisController {
    private final PromptPreflight preflight;

    public PromptAnalysisController(PromptPreflight preflight) {
        this.preflight = preflight;
    }

    @PostMapping(path = "/v1/chat/analyze", consumes = MediaType.APPLICATION_JSON_VALUE,
        produces = MediaType.APPLICATION_JSON_VALUE)
    public Mono<PromptQuote> analyze(@RequestHeader("X-User-Id") UUID userId, @RequestBody AnalysisRequest request) {
        if (request.prompt() == null || request.prompt().isBlank() || request.prompt().length() > 8192
                || request.maxTokens() < 1 || request.maxTokens() > 4096) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid prompt or max_tokens");
        }
        return preflight.analyze(userId, request.prompt(), request.maxTokens(), request.model())
            .map(PromptQuote::withoutFingerprint)
            .onErrorMap(IllegalArgumentException.class,
                error -> new ResponseStatusException(HttpStatus.BAD_REQUEST, error.getMessage(), error))
            .onErrorMap(error -> error instanceof DataAccessException || error instanceof TimeoutException,
                error -> new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Prompt analysis storage unavailable", error));
    }

    public record AnalysisRequest(String prompt, @JsonProperty("max_tokens") int maxTokens, String model) {}
}

