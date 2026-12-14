package com.example.llmledger.application.gateway;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;

class PiiMaskingSessionTest {
    @Test
    void masksOnlyConfigValuesAndNeverEchoesCredentials() {
        String input = "spring.data.redis.host=192.0.2.18\nspring.data.redis.password=synthetic_value!\n"
            + "user_email=demo_user@example.org\nbackup_email=demo_user@example.org";
        StepVerifier.create(PiiGuardService.protect(ChatInput.text(input), true, (masked, cache) -> {
            assertTrue(!cache);
            String text = masked.messages().getFirst().content();
            assertEquals("spring.data.redis.host=<HOST_1>\nspring.data.redis.password=<PASSWORD_1>\n"
                + "user_email=<EMAIL_1>\nbackup_email=<EMAIL_1>", text);
            try (var second = new PiiMaskingSession(masked)) {
                assertEquals(masked, second.maskedInput());
            }
            return Flux.just("<PASS", "WORD_1> <HOST_1> <EMA", "IL_1>");
        })).expectNext("<PASSWORD_1> <HOST_1> ", "demo_user@example.org")
            .expectComplete().verify(Duration.ofSeconds(5));
    }

    @Test
    void masksKoreanServiceAndLandlineNumbersAndRestoresSplitPhoneTokens() {
        String input = "문의처 1588-0000, 1644-0000, 1899-0000. 유선 02-000-0000, 031-0000-0000, 휴대폰 011-000-0000. "
            + "계좌 000-00-000000, 일시 2026-12-14.";
        StepVerifier.create(PiiGuardService.protect(ChatInput.text(input), true, (masked, cache) -> {
            assertTrue(!cache);
            assertEquals("문의처 <PHONE_1>, <PHONE_2>, <PHONE_3>. 유선 <PHONE_4>, <PHONE_5>, 휴대폰 <PHONE_6>. "
                + "계좌 <ACCOUNT_1>, 일시 2026-12-14.", masked.messages().getFirst().content());
            return Flux.just("<PH", "ONE_1> / <PHO", "NE_4> / <PHON", "E_5>");
        })).expectNext("1588-0000 / ", "02-000-0000 / ", "031-0000-0000")
            .expectComplete().verify(Duration.ofSeconds(5));
    }

    @Test
    void masksVehiclesAndAnInlineCustomerCompanyWithSafeChunkRestoration() {
        String input = "고객사명: 가상정산, 차량번호 00가0000의 내역과 000허0000인 건, "
            + "<CAR_NUMBER_1>, 주문코드 A00가0000B, 3402020원";
        StepVerifier.create(PiiGuardService.protect(ChatInput.text(input), true, (masked, cache) -> {
            assertTrue(!cache);
            assertEquals("고객사명: <ORG_1>, 차량번호 <CAR_NUMBER_2>의 내역과 <CAR_NUMBER_3>인 건, "
                + "<CAR_NUMBER_1>, 주문코드 A00가0000B, 3402020원", masked.messages().getFirst().content());
            return Flux.just("<CAR_N", "UMBER_2>과 <CAR_", "NUMBER_3>, <CAR_NUMBER_1>, <OR", "G_1>");
        })).expectNext("00가0000과 ", "000허0000, <CAR_NUMBER_1>, ", "가상정산")
            .expectComplete().verify(Duration.ofSeconds(5));
    }

    @Test
    void masksCompactLabeledIdentifiersWithoutChangingUnlabeledNumbers() {
        String input = """
            휴대전화 번호: 01000000000, 대체 전화번호: 010 0000 0001
            주민등록번호: 0000001000000
            주문번호: 01000000000, 거래번호: 0000001000000
            처리 건수: 18, 결제액: 125,000원
            """;
        try (var session = new PiiMaskingSession(ChatInput.text(input))) {
            assertEquals("""
                휴대전화 번호: <PHONE_1>, 대체 전화번호: <PHONE_2>
                주민등록번호: <RRN_1>
                주문번호: 01000000000, 거래번호: 0000001000000
                처리 건수: 18, 결제액: 125,000원
                """, session.maskedInput().messages().getFirst().content());
        }
    }

    @Test
    void masksLabeledDocumentFieldsAndPreservesOtherNumericValues() {
        String text = """
            배송 주소: 예시시 모의구 가상로 0 000호, 결제액: 125,000원
            사번: EMP-0000-000
            학번: 000000000
            포트폴리오 URL: https://example.org/customer?token=sk-synthetic1234
            SNS 계정: @synthetic_user
            거래일: 2026-12-11, 처리 건수: 18
            """;
        try (var session = new PiiMaskingSession(ChatInput.text(text))) {
            assertEquals("""
                배송 주소: <ADDRESS_1>, 결제액: 125,000원
                사번: <ID_1>
                학번: <ID_2>
                포트폴리오 URL: <LINK_1>
                SNS 계정: <LINK_2>
                거래일: 2026-12-11, 처리 건수: 18
                """, session.maskedInput().messages().getFirst().content());
            StepVerifier.create(session.restore(Flux.just("<LI", "NK_1>")))
                .expectNext("<LINK_1>").expectComplete().verify(Duration.ofSeconds(5));
        }
        StepVerifier.create(PiiGuardService.protect(ChatInput.text("<LINK_1>"), true, (masked, cache) -> {
            assertTrue(!cache);
            return Flux.just(masked.messages().getFirst().content());
        })).expectNext("<LINK_1>").expectComplete().verify(Duration.ofSeconds(5));
    }

    @Test
    void masksCustomerInProseAndDoesNotRestoreCredentialInOutput() {
        var input = ChatInput.text("고객 예시인(000000-1000000, 010-0000-0000)의 결제 125,000원과 `sk-test-0000000000` 오류를 요약해줘.");
        try (var session = new PiiMaskingSession(input)) {
            assertEquals("고객 <NAME_1>(<RRN_1>, <PHONE_1>)의 결제 125,000원과 `<API_KEY_1>` 오류를 요약해줘.",
                session.maskedInput().messages().getFirst().content());
            StepVerifier.create(session.restore(Flux.just("<API_", "KEY_1> <NAME_1>")))
                .expectNext("<API_KEY_1> 예시인").expectComplete().verify(Duration.ofSeconds(5));
        }
    }

    @Test
    void masksKnownEntitiesAndCompoundIdentifiersWhilePreservingMetrics() {
        String input = """
            이력서를 검토해줘.
            지원자명: 예시인
            회사명: 가상전자
            예시인은 가상전자에서 매출을 18% 늘렸고 경력은 7년입니다.
            제 이름은 알파벳 X로 시작하고 2000년생 예시시 모의구 거주자입니다.
            00년생 19학번입니다.
            """;
        try (var session = new PiiMaskingSession(ChatInput.text(input))) {
            assertEquals("""
                이력서를 검토해줘.
                지원자명: <NAME_1>
                회사명: <ORG_1>
                <NAME_1>은 <ORG_1>에서 매출을 18% 늘렸고 경력은 7년입니다.
                제 이름은 알파벳 <QUASI_1>로 시작하고 <QUASI_2> 거주자입니다.
                <QUASI_3>입니다.
                """, session.maskedInput().messages().getFirst().content());
        }
    }

    @Test
    void masksFiveFormatsAndDoesNotReuseLiteralPlaceholders() {
        var input = ChatInput.text("<PHONE_1> 010-0000-0000 000000-1000000 000-00-000000 hello@example.org sk-test_key123");
        try (var session = new PiiMaskingSession(input)) {
            assertEquals("<PHONE_1> <PHONE_2> <RRN_1> <ACCOUNT_1> <EMAIL_1> <API_KEY_1>",
                session.maskedInput().messages().getFirst().content());
            StepVerifier.create(session.restore(Flux.just("<PHONE_1> <PHONE_2>")))
                .expectNext("<PHONE_1> 010-0000-0000").expectComplete().verify(Duration.ofSeconds(5));
        }
    }

    @Test
    void preservesUnknownAndIncompleteTokensAndDiscardsMappingOnCancel() {
        try (var session = new PiiMaskingSession(ChatInput.text("010-0000-0000"))) {
            StepVerifier.create(session.restore(Flux.just("<PH", "ONE_1><OTHER_8> <PHONE_")))
                .expectNext("010-0000-0000<OTHER_8> ", "<PHONE_").expectComplete().verify(Duration.ofSeconds(5));
        }

        StepVerifier.create(PiiGuardService.protect(ChatInput.text("010-0000-0000"), true, (masked, cache) -> {
            assertTrue(!cache);
            assertEquals("<PHONE_1>", masked.messages().getFirst().content());
            return Flux.just("before <PH").concatWith(Flux.never());
        })).expectNext("before ").thenCancel().verify(Duration.ofSeconds(5));
    }
}
