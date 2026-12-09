package com.example.llmledger.application.gateway;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.function.BiFunction;
import reactor.core.publisher.Flux;

final class PiiGuardService {
    private PiiGuardService() {}

    static Flux<String> protect(ChatInput input, boolean cacheAllowed,
                                BiFunction<ChatInput, Boolean, Flux<String>> execute) {
        return Flux.using(() -> new PiiMaskingSession(input), session ->
            session.restore(execute.apply(session.maskedInput(), cacheAllowed && !session.hasSensitiveData())),
            PiiMaskingSession::close);
    }

    static String fingerprint(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 unavailable", error);
        }
    }
}