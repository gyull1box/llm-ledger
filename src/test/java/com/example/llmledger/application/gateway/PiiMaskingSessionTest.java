package com.example.llmledger.application.gateway;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;

class PiiMaskingSessionTest {
    @Test
    void masksFiveFormatsAndDoesNotReuseLiteralPlaceholders() {
        var input = ChatInput.text("<PHONE_1> 010-1234-5678 901010-1234567 123-45-678901 hello@example.org sk-test_key123");
        try (var session = new PiiMaskingSession(input)) {
            assertEquals("<PHONE_1> <PHONE_2> <RRN_1> <ACCOUNT_1> <EMAIL_1> <API_KEY_1>",
                session.maskedInput().messages().getFirst().content());
            assertEquals("<PHONE_1> 010-1234-5678", session.restoreText("<PHONE_1> <PHONE_2>"));
        }
    }

    @Test
    void preservesUnknownAndIncompleteTokensAndDiscardsMappingOnCancel() {
        try (var session = new PiiMaskingSession(ChatInput.text("010-1234-5678"))) {
            StepVerifier.create(session.restore(Flux.just("<PH", "ONE_1><OTHER_8> <PHONE_")))
                .expectNext("010-1234-5678<OTHER_8> ", "<PHONE_").expectComplete().verify(Duration.ofSeconds(5));
        }

        StepVerifier.create(PiiGuardService.protect(ChatInput.text("010-1234-5678"), true, (masked, cache) -> {
            assertTrue(!cache);
            assertEquals("<PHONE_1>", masked.messages().getFirst().content());
            return Flux.just("before <PH").concatWith(Flux.never());
        })).expectNext("before ").thenCancel().verify(Duration.ofSeconds(5));
    }
}