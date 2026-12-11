package com.example.llmledger.adapter.out.llm;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import reactor.test.StepVerifier;

@EnabledIfEnvironmentVariable(named = "RUN_OLLAMA_PRIVACY_EVALUATION", matches = "true")
class LocalDocumentPrivacyEvaluationTest {
    private final LocalDocumentPrivacyModel model = new LocalDocumentPrivacyModel("qwen2.5:7b");

    @ParameterizedTest(name = "{0}")
    @MethodSource("documents")
    void evaluatesSyntheticDocument(String description, String document, List<String> identifiers, List<String> expected) {
        StepVerifier.create(model.preview(document)).assertNext(result -> {
            for (String identifier : identifiers) {
                assertFalse(result.contains(identifier), () -> "Unmasked synthetic identifier: " + identifier + "\n" + result);
            }
            for (String value : expected) {
                assertTrue(result.contains(value), () -> "Changed required value: " + value + "\n" + result);
            }
        }).expectComplete().verify(Duration.ofSeconds(50));
    }

    static Object[][] documents() {
        return new Object[][]{
            {"경력기술서", "경력기술서를 요약해 줘. 누리온시스템에서 7년 근무했고 전환율을 18% 높였다. 연락처 010-0000-0000.",
                List.of("누리온시스템", "010-0000-0000"), List.of("경력기술서를 요약해 줘.", "7년", "18%")},
            {"간접 식별 단서", "서류를 검토해 줘. 제 이름은 알파벳 K로 시작하고 1995년생 서울 강남구 거주자입니다. 개발 경력은 6년입니다.",
                List.of("알파벳 K로", "1995년생", "강남구"), List.of("서류를 검토해 줘.", "6년")},
            {"결제 상담", "고객 홍길동(901010-1234567, 010-1234-5678)의 2026-12-11 결제액 125,000원과 sk-live-9876543210 연동 오류를 요약해 줘.",
                List.of("홍길동", "901010-1234567", "010-1234-5678", "sk-live-9876543210"),
                List.of("2026-12-11", "125,000원", "연동 오류를 요약해 줘.")},
            {"업무 지표만 있는 입력", "2026-12-11 기준 전환율 18%, 결제액 125,000원, 근무 7년을 표로 정리해 줘.",
                List.of(), List.of("2026-12-11 기준 전환율 18%, 결제액 125,000원, 근무 7년을 표로 정리해 줘.")}
        };
    }
}
