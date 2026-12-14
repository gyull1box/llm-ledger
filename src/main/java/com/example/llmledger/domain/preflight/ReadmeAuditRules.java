package com.example.llmledger.domain.preflight;

import com.example.llmledger.domain.preflight.PromptQuote.Feedback;
import com.example.llmledger.domain.preflight.PromptQuote.Quality;
import java.util.List;
import java.util.regex.Pattern;

final class ReadmeAuditRules {
    private static final Pattern README = Pattern.compile("(?i)\\bREADME(?:\\.md)?\\b");
    private static final Pattern REWRITE = Pattern.compile("작성|고쳐|수정|보완|갱신|rewrite|update", Pattern.CASE_INSENSITIVE);
    private static final Pattern AUDIT = Pattern.compile("검증|확인|검토|검사|대조|팩트체크|audit", Pattern.CASE_INSENSITIVE);
    private static final Pattern EVIDENCE = Pattern.compile("로컬|실측|실제\\s*API|서버\\s*실행|local", Pattern.CASE_INSENSITIVE);
    private static final Pattern TESTS = Pattern.compile("테스트|src/test|gradlew\\s+test", Pattern.CASE_INSENSITIVE);
    private static final Pattern SECTIONS = Pattern.compile("(?:섹션|목차|항목)\\s*\\((?<items>[^)]+)\\)");
    private static final Pattern PROJECT_FLOW =
        Pattern.compile("Mermaid|트레이드오프|2-Phase|아키텍처\\s*흐름", Pattern.CASE_INSENSITIVE);

    private ReadmeAuditRules() {}

    static boolean isStructured(String text) {
        return text.startsWith("현재 README.md를 실제 프로젝트 코드(src/main, src/test)와")
            && text.contains("### 1단계. 로컬 실측과 팩트체크")
            && text.contains("### 2단계. 사용자 관점에서 README.md 재작성")
            && text.contains("### 3단계. 최종 보고");
    }

    static boolean matches(String text) {
        return README.matcher(text).find() && REWRITE.matcher(text).find() && AUDIT.matcher(text).find()
            && EVIDENCE.matcher(text).find() && TESTS.matcher(text).find() && PROJECT_FLOW.matcher(text).find();
    }

    static PromptRules.Result optimize(String input, int maxTokens) {
        var sections = SECTIONS.matcher(input);
        String prompt = sections.find()
            ? detailed(sections.group("items").replaceAll("\\s+", " ").strip())
            : concise();
        return new PromptRules.Result(prompt, maxTokens, new Quality(75, 100),
            List.of(new Feedback(FeedbackType.CONTEXT_REORDERED, "문서 검증·재작성·보고를 실행 순서에 맞춰 정리했습니다.")));
    }

    private static String detailed(String outline) {
        return """
            현재 README.md를 실제 프로젝트 코드(src/main, src/test)와 로컬 실행 결과를 기준으로 다시 검증하고 작성한다.

            ### 1단계. 로컬 실측과 팩트체크
            1. `./gradlew test`를 실행하고 테스트 클래스, 검증 항목, 통과·실패·건너뛴 결과를 기록한다.
            2. `docker compose up -d`로 인프라를 띄우고 Spring Boot를 실행한다. 구현된 `POST /v1/chat/analyze`, `POST /v1/chat/completions`, `GET /v1/credits/{userId}`, `POST /v1/admin/reconcile/{userId}`의 입력과 실제 HTTP 상태·JSON을 `curl`로 확인한다.
            3. 기존 README.md의 경로·필드·테이블·수치를 서비스, 컨트롤러, `001-init.sql`과 실측 결과에 대조한다.

            ### 2단계. 사용자 관점에서 README.md 재작성
            - 처음 보는 독자가 따라갈 순서: %s.
            - 실행 응답에서 관측한 값만 예시에 사용한다. 미구현 기능이나 미측정 지연·절감률은 빼고, 검증이 막힌 항목은 조건과 재현 명령을 명시한다.
            - `src/test`의 단위·통합 테스트를 클래스별로 표에 정리한다. 동시 홀딩, SSE 중단 정산, PII 복원, 비용 역전 방지, 홀딩 회수와 원장 대사를 포함한다.

            ### 3단계. 최종 보고
            - 수정·삭제한 기존 주장과 실제 실행한 테스트 및 curl 결과를 요약한다.
            """.formatted(outline).stripTrailing();
    }

    private static String concise() {
        return """
            현재 README.md를 실제 프로젝트 코드(src/main, src/test)와 로컬 실행 결과로 검증하고 재작성한다.

            ### 1단계. 로컬 실측과 팩트체크
            Gradle 테스트와 로컬 서버의 curl 호출을 실제로 실행한다. 컨트롤러·DDL·테스트와 응답을 기존 문서에 대조한다.

            ### 2단계. 사용자 관점에서 README.md 재작성
            한 줄 요약과 해결 과제 → Mermaid 아키텍처 → 실제 API 입출력 → 트레이드오프 → 문제 해결 사례 → 로컬 실행과 테스트 순서로 작성한다. 관측한 수치와 구현만 기재하고 테스트 클래스별 검증 항목을 표로 정리한다.

            ### 3단계. 최종 보고
            수정·삭제한 주장, 테스트 결과와 실제 HTTP 응답, 검증하지 못한 항목을 정리한다.
            """.stripTrailing();
    }
}
