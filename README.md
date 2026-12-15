# llm-ledger

**[포트폴리오 바로가기 (PDF · 4쪽)](docs/llm-ledger-portfolio.pdf)**

서버를 실행하지 않고도 배포 체크리스트와 환불 안내 문자 사례에서 예상 비용 변화, 민감정보 마스킹, 구어체 정제 결과를 실제 화면으로 비교할 수 있다.

## 1. 한 줄 요약

**LLM에 메시지를 보내기 전에 전달할 내용과 예상 비용을 보여주고, 실행이 끝나면 실제 사용량에 따라 크레딧을 정산하는 게이트웨이다.**

## 2. 해결 과제

- **요청의 의도와 원문 보존.** Java가 민감정보를 가린 뒤 작업 목적과 제약을 정리한다. 웹 검토에서는 Gemini가 실행용 프롬프트 또는 보완 질문을 생성한다. 키가 없거나 호출 및 응답 검증에 실패하면 로컬 규칙을 사용한다.
- **승인 전에 비용 확인.** 입력이 길어져도 출력 상한과 모델 단가에 따라 예상 크레딧은 줄 수 있다. 검토 화면은 입력·출력 토큰, 모델별 비교 견적, 실행 전 예약액을 구분한다.
- **연결 중단과 저장 실패에 대비한 정산.** 실행 전 잔액을 예약하고, 종료 후 청구와 반환을 기록한다. 요청 ID로 진행 중인 정산과 확정 원장을 조회할 수 있다.

예를 들어 브라우저 창을 닫을 때 Redis 환불이 두 번 실행되는 문제를 설명하고 `AtomicBoolean`과 `Lua Script` 중 무엇을 써야 하는지 묻는 요청을 넣었다. 게이트웨이는 목적을 아래처럼 정리하고, 비교 대상과 수정 코드 요청을 별도 항목에 담았다.

> Spring WebFlux SSE 스트리밍 클라이언트 연결 종료 시 중복 환불(이중 적립) 버그 원인 분석 및 해결 방안 도출

검토 시 게이트웨이의 실행 크레딧은 차감하지 않는다. Gemini API 사용량은 Google 프로젝트에 별도로 집계된다. 승인하면 검토한 메시지로 실행하고, 실행 결과와 정산 내역을 확인할 수 있다. [API 예시](#4-로컬에서-확인한-api-입출력)에서 실제 입력과 응답을 볼 수 있다.

## 3. 검토와 실행의 2-Phase 흐름

```mermaid
sequenceDiagram
    actor User as 사용자 또는 Agent
    participant GW as WebFlux 게이트웨이
    participant Redis
    participant PG as PostgreSQL·pgvector
    participant Model as WireMock 또는 공급자
    participant Compiler as Gemini API

    rect rgb(239, 247, 255)
        Note over User,GW: Phase 1 · 검토
        alt 시연 화면
            User->>GW: POST /v1/chat/completions + X-Review-Only
            GW->>GW: Java 민감정보 마스킹
            opt GEMINI_API_KEY 설정
                GW->>Compiler: 시스템 지침과 마스킹된 입력
                Compiler-->>GW: JSON 응답 또는 호출 실패
            end
            GW->>GW: 응답 검증, 필요 시 로컬 처리, 견적 계산
            GW-->>User: 미리보기, 비교 견적, 예약 예상액
        else 견적 API
            User->>GW: POST /v1/chat/analyze
            GW->>GW: 로컬 마스킹과 최적화
            GW->>PG: 사용자별 최근 유사 이력 조회
            GW->>Redis: 견적 저장, TTL 300초
            GW-->>User: quoteId, 최적화 프롬프트, 실행 옵션
        end
    end
    rect rgb(238, 252, 245)
        Note over User,Redis: Phase 2 · 승인 실행 및 정산
        User->>GW: POST /v1/chat/completions + Idempotency-Key
        GW->>Redis: Lua로 크레딧 예약
        alt 응답 캐시 적중
            GW->>PG: 저장된 응답 조회
        else 모델 호출
            GW->>Model: 실행 프롬프트 전달
            Model-->>GW: 응답 또는 SSE 이벤트
        end
        GW-->>User: 응답 또는 SSE
        GW->>Redis: 청구·반환 확정, 아웃박스 등록
        Redis-->>PG: 릴레이가 요청 ID 기준으로 원장 적재
        User->>GW: GET /v1/credits/{userId}/settlements/{requestId}
        GW-->>User: 정산 상태와 확정 금액
    end
```

검토는 모델을 호출하기 전에 끝나며 크레딧을 예약하지 않는다. 견적을 실행할 때는 최초 모델·메시지·`max_tokens`를 다시 보내고 `quoteId`와 `selectedOptionId`를 지정한다. 시연 화면의 승인 버튼은 검토한 메시지를 `gateway` 경로로 실행한다.

## 4. 로컬에서 확인한 API 입출력

아래 값은 2026-12-14 격리된 로컬 게이트웨이에 직접 요청해 확인했다. 실측 환경은 WSL PostgreSQL 18.7+pgvector 0.8.1, Redis, WireMock 3.13.1이었다. 기본 Compose 예제는 [PostgreSQL 16](docker-compose.yml)을 사용한다. JSON 예시는 실제 응답의 일부 필드를 발췌했다.

### 프롬프트 분석과 비용 비교

`POST /v1/chat/analyze`에 `X-User-Id`와 다음 입력을 보냈다.

```json
{
  "model": "gpt-4o",
  "max_tokens": 800,
  "prompt": "오늘 새벽 2시부터 4시까지 DB 인덱스 재구성 작업 때문에 결제 서비스가 일시 중단됩니다. 고객센터 문의 폭주하지 않게 앱 공지사항 문구 정중하게 작성해 주세요. 문의처는 1588-0000 입니다."
}
```

**HTTP 200 응답 발췌**

```json
{
  "quoteId": "81735f1f-98c0-43bc-8ba1-54091a99bbc6",
  "originalMaxTokens": 800,
  "optimizedMaxTokens": 400,
  "complexity": "MEDIUM",
  "recommendedOptionId": "OPT_2_PROMPT_ONLY",
  "costComparison": {
    "baselineOriginal": { "inputTokens": 97, "outputTokens": 800, "totalEstimatedCredits": 8242500 },
    "options": [
      { "optionId": "OPT_1_MODEL_AND_PROMPT", "selectable": false, "estimate": null },
      {
        "optionId": "OPT_2_PROMPT_ONLY",
        "selectable": true,
        "estimate": { "inputTokens": 247, "outputTokens": 400, "totalEstimatedCredits": 4617500 },
        "savedCredits": 3625000,
        "savingRate": "44.0%"
      }
    ]
  }
}
```

이 요청은 문의처를 `<PHONE_1>`로 마스킹하고 `PII_MASKED_WARNING`을 반환한다. 검토 결과는 목적을 한 줄로 정리하고 작업 시간, 중단 사유, 문의처, 말투를 별도 조건으로 배치한다. 입력은 97에서 247토큰으로 늘었고 출력 상한은 800에서 400으로 줄었다. `gpt-4o` 예시 단가를 적용한 견적은 8,242,500에서 4,617,500크레딧으로 낮아졌다. 시연 화면의 **예상 최대 크레딧**은 `gateway` 실행 경로의 별도 예약액이다. 확정 청구액은 실행 뒤 원장에서 조회한다.

### 검토, 실행, 정산 조회

| 실제 로컬 호출 | 관측한 응답 |
| --- | --- |
| `POST /v1/chat/completions` + `X-Review-Only: true` | HTTP 200. NPE 예시의 `maskedInput.messages[0].content`에서 인사말이 제거됐고 `대상 코드`가 원본과 일치했다. `feedback`에 `BOILERPLATE_REMOVED`가 포함됐으며 `estimatedHoldCredits`는 2,514였다. |
| `POST /v1/chat/completions` | `{"model":"gateway","messages":[{"role":"user","content":"hello"}],"max_tokens":64,"stream":false,"cache":false}`를 보냈다. HTTP 200, `choices[0].message.content`는 `Hello from fallback-mock`이었다. |
| `GET /v1/credits/{userId}` | HTTP 200. 시드 1,000,000크레딧에서 `balanceCredits=999988`, `settlement.chargedCredits=12`를 확인했다. |
| `GET /v1/credits/{userId}/settlements/{requestId}` | HTTP 200. 아래와 같은 확정 원장을 확인했다. `requestId`는 실행 시 보낸 `Idempotency-Key`다. |
| `POST /v1/admin/reconcile/{userId}` | HTTP 200. 로컬 관리자 토큰으로 호출해 `{"reconciliationId":null,"expectedCredits":999988,"observedCredits":999988,"status":"MATCHED"}`를 확인했다. |

```json
{
  "requestId": "e94e8728-6cf1-4ebd-8e90-269e57968f27",
  "settlement": {
    "outcome": "COMPLETED",
    "state": "RECORDED",
    "heldCredits": 195,
    "settledCredits": 12,
    "releasedCredits": 183,
    "streamedTokens": 5,
    "billingSource": "FALLBACK",
    "executedModel": "fallback-mock"
  }
}
```

## 5. 아키텍처 트레이드오프

| 영역 | 선택 | 얻는 점과 제약 |
| --- | --- | --- |
| 검토 | Java 마스킹과 비용 계산, Gemini 컴파일, 로컬 규칙 폴백 | Gemini 사용 시 마스킹된 요청이 Google에 전송된다. 키 없이도 로컬 규칙으로 검토할 수 있다. |
| 비용 | `ModelTariff`, `CostComparison`, `RoutingOption` | 입력·출력·캐시 단가를 분리한다. 견적은 토큰 추정치를 쓰고, 홀딩은 프레이밍 여유와 허용된 폴백도 고려한다. 모델 단가는 현재 [설정 파일](src/main/resources/application.yml)의 카탈로그에서 읽는다. |
| 예약과 정산 | Redis Lua, TTL 홀딩, 비동기 아웃박스 | 동시 잔액 변경을 원자화한다. 원장 기록을 기다리는 동안 조회에는 `HELD` 또는 `PENDING_LEDGER`가 나타날 수 있다. |
| 실행 | Spring WebFlux·Netty, Resilience4j, SSE | 첫 출력 전에 발생한 가용성 장애에서는 구성된 폴백을 시도한다. 첫 출력 뒤 연결이 끊기면 전달한 부분을 정산한다. |
| 영속화 | R2DBC, PostgreSQL, pgvector | `user_credits`, `settlement_ledger`, `semantic_cache`, `reconciliation_audit_log`를 사용한다. 원장에 동일 요청 ID를 두 번 삽입하지 않는다. [초기 DDL](infra/postgres/001-init.sql) |

진입점은 [PromptAnalysisController](src/main/java/com/example/llmledger/adapter/in/web/PromptAnalysisController.java), [StreamingController](src/main/java/com/example/llmledger/adapter/in/web/StreamingController.java), [CreditController](src/main/java/com/example/llmledger/adapter/in/web/CreditController.java), [ReconciliationController](src/main/java/com/example/llmledger/adapter/in/web/ReconciliationController.java)다. [PromptPreflight](src/main/java/com/example/llmledger/application/gateway/PromptPreflight.java)에서 견적을 만들고 [CompletionExecution](src/main/java/com/example/llmledger/application/gateway/CompletionExecution.java)에서 원본 또는 승인 옵션을 선택한다. [SettlementView](src/main/java/com/example/llmledger/domain/settlement/SettlementView.java)가 조회 상태를 정의한다.

## 6. 개발 중 해결한 트러블슈팅 4가지

| 증상 | 수정 | 확인 |
| --- | --- | --- |
| 코드나 인용이 섞인 요청에서 원문 전체가 유지됨 | 코드 펜스를 먼저 분리하고 자연어만 최적화한다. README 실측 요청은 검증→작성→보고의 실행 지시로 정리한다. | NPE와 README 예시의 로컬 미리보기를 확인했다. `PromptOptimizerGeneralizationTest`에서 코드 원문과 요청한 README 항목의 보존을 검증한다. |
| 구조화가 시연의 토큰 합계를 늘려 기본 예시가 원문으로 복귀함 | 모델 견적은 입력·출력 단가로 판단한다. 시연의 예약액이 늘어나는 경우에는 자동으로 낮춘 출력 상한을 가능한 범위에서 한 번 더 조정한다. 비용을 맞출 수 없으면 원본으로 복귀한다. | 수정 전 WebFlux 예시는 `ALREADY_OPTIMIZED`로 돌아왔다. 수정 후 입력은 139→344토큰, 출력 상한은 800→595토큰이었고, 예약액 2,817크레딧을 유지하면서 구조화 결과를 반환했다. |
| SSE 취소와 오류 경합에서 중복 정산이나 홀딩 누락 위험 | `Flux.usingWhen`과 `AtomicBoolean`으로 종료 처리를 모으고 예약 응답 전 취소를 처리한다. | `StreamingSettlementTest`에서 취소·오류 경합을 검증한다. Redis와 PostgreSQL을 포함한 경우는 `GatewayContainersTest`에 있다. |
| PostgreSQL 적재에 실패하면 원장 기록이 늦어짐 | 아웃박스를 재시도하고 실패 건을 Redis Stream의 DLQ로 격리한다. 복구한 이벤트는 동일 요청 ID로 적재한다. | 이번 로컬 실행에서 정상 요청의 `RECORDED`와 대사 `MATCHED`를 확인했다. 장애 주입과 재처리 시나리오는 `GatewayContainersTest`와 [정산 장애 대응 가이드](docs/settlement-recovery.md)에 있다. |

## 7. 로컬 0원 실행과 테스트 검증

### 기본 실행

JDK 25와 Docker Compose를 준비한다. 외부 호출 없이 테스트하려면 `GEMINI_API_KEY`가 없는 환경에서 아래 명령을 실행한다. 기본 실행 모델은 WireMock이다.

```powershell
docker compose up -d --wait postgres redis wiremock
docker compose exec postgres psql -U gateway -d gateway -c "INSERT INTO user_credits (user_id, balance_credits) VALUES ('00000000-0000-4000-8000-000000000002', 1000000) ON CONFLICT DO NOTHING;"
.\gradlew.bat bootRun
```

macOS와 Linux에서는 `./gradlew bootRun`을 실행한다. 서버를 실행한 컴퓨터에서 기본 포트 `8080`의 `/actuator/health`가 `UP`을 반환하면 같은 서버의 `/privacy-chat/index.html`을 브라우저에서 연다. **예시 불러오기 → 요청 검토 → 승인 후 실행** 순으로 진행하면 검토 결과와 WireMock 실행 응답을 볼 수 있다. 결과를 보고 있을 때 **예시 불러오기**를 누르면 이전 검토가 취소된다. 포트는 `SERVER_PORT`로 변경할 수 있다. 새 데이터 볼륨은 [초기 DDL](infra/postgres/001-init.sql)을 사용한다.

별도 터미널에서 로컬 실행과 정산 조회를 재현할 수 있다.

```powershell
$base = 'http://127.0.0.1:8080'
$user = '00000000-0000-4000-8000-000000000002'
$id = [guid]::NewGuid().ToString()
$body = '{"model":"gateway","messages":[{"role":"user","content":"hello"}],"max_tokens":64,"stream":false,"cache":false}'
$body | curl.exe -sS -H "X-User-Id: $user" -H "Idempotency-Key: $id" -H 'Content-Type: application/json' --data-binary '@-' "$base/v1/chat/completions"
curl.exe -sS -H "X-User-Id: $user" "$base/v1/credits/$user/settlements/$id"
```

검토 전용 요청은 `X-Review-Only: true`를 사용한다. 민감정보 미리보기의 `428` 응답을 승인할 때는 같은 입력과 요청 ID에 `X-Privacy-Approval`을 추가한다. 인증을 켠 운영 환경에서는 등록한 프로젝트·사용자의 Bearer 토큰을 사용한다.

### 테스트와 관측 범위

Windows에서 `.\gradlew.bat test`, macOS와 Linux에서 `./gradlew test`를 실행한다. Testcontainers 통합 테스트에는 Docker가 필요하다.

| 테스트 클래스 | 검증하는 시나리오 |
| --- | --- |
| `GatewayContainersTest` | 동시 선홀딩, SSE 중단 환불, 유령 홀딩·체크포인트 회수, ACK 경계, 소유자별 원장 조회와 사용량, 대사 보호, 폴백, 캐시 적중, PII 청크 복원, 아웃박스·DLQ 장애 복구와 중복 차감 방지. |
| `StreamingSettlementTest` | 전달한 출력만 정산, 예약 응답 전 취소, 완료·실패 정산, ACK 스냅샷과 취소 경합. |
| `PromptAnalysisControllerTest` | 사용자별 유사 이력과 견적 저장, 공지문 대표번호 마스킹과 조건 분리, 모델별 비교 비용, 단일 문장의 비용 상한과 고복잡도 요청의 모델 유지. |
| `ContextualReviewTest` | 로컬 검토에서 요청과 입력 자료 분리, 민감정보 보호, 조건 누락 시 보완 안내와 비용에 따른 후보 선택. |
| `PromptOptimizerGeneralizationTest` | NPE 코드 원문, 조건·의도 보존, 비용 역전 차단, 명확한 단문 패스스루, README 실측 규칙과 기본 WebFlux 예시의 구조화. |
| `ComprehensivePreflightVerificationTest` | 정산 조회, 배포 체크리스트, 환불 안내 초안, NPE 분석, 락 비교, 고복잡도 설계, 기존 헤더 보존의 7가지 시나리오와 비용 폴백. |
| `PromptOptimizerTest` | 경로 추천의 장소·시간 조건과 명시한 출력 형식의 보존. |
| `SelectedCompletionTest` | 승인 옵션과 원본 실행, 다운그레이드 제한, 부분 정산, 타 사용자 견적 거절. |
| `StreamingControllerTest`, `PiiApprovalExpiryTest` | SSE 시작 전 428·402 처리, 승인 유효기간과 요청 연결, 승인 시 Gemini 재호출 없이 검토한 가명본 사용. |
| `PiiMaskingSessionTest`, `DocumentPrivacyTest` | 차량번호와 명시된 고객사명 등 직접 식별자 마스킹, 청크 경계 복원, 매핑 폐기, 금액·주문코드 보존과 잘못된 후보 거절. |
| `LocalDocumentPrivacyHttpTest`, `LocalDocumentPrivacyEvaluationTest` | 로컬 HTTP 스텁의 마스킹·`no-store`·503 처리, 선택 Ollama 실모델의 합성 문서 평가. |
| `ProjectAuthenticationFilterTest` | 프로젝트 간 격리, 자격 증명 설정, ACK와 정산 조회의 소유권. |
| `ModelRoutingTest`, `ProviderAdaptersTest`, `ProviderHttpClientTest` | 가용성 장애와 타임아웃 폴백, 첫 출력 후 전환 차단, 공급자 요청·이벤트·인증 헤더. |
| `ModelPricingRegistryTest`, `OptimizationDecisionTest` | 모델 단가, 캐시 할인, 정수 범위와 승인 상태. |
| `SettlementQueueAlertsTest` | 아웃박스·DLQ 경보 임계치, 관측 실패와 복구. |
| `GeminiCompilerClientTest` | 로컬 HTTP 서버에서 전송 전 마스킹, JSON 응답 검증, 비용 비교와 API 실패 시 로컬 전환을 확인한다. |

테스트별 통과·실패·건너뜀은 `build/reports/tests/test/index.html`에서 확인할 수 있다. Docker 통합 테스트와 선택 Ollama 평가는 실행 환경에 따라 건너뛸 수 있다. k6는 별도로 실행한다.

<details>
<summary>선택 검증 및 연동</summary>

**Gemini 요청 검토**를 사용하려면 서버 환경 변수 `GEMINI_API_KEY`를 설정하고 서버를 재시작한다. 키를 저장소나 브라우저에 입력하지 않는다. 웹의 **요청 검토**와 `POST /v1/chat/analyze?format=compiler-v3`에 적용된다. 기본 분석 API의 응답 계약은 유지한다.

기본 모델 `gemini-2.5-flash`에 대해 Google이 사용 불가 응답(404)을 반환하면 [권장 대체 모델](https://ai.google.dev/gemini-api/docs/deprecations#gemini-25-flash-models)을 지정할 수 있다. PowerShell에서 다음 두 명령을 같은 창에서 실행한다.

```powershell
$env:GEMINI_API_URL = 'https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash-lite:generateContent'
.\gradlew.bat bootRun
```

Java는 [시스템 프롬프트](src/main/resources/prompts/compiler-v3.txt)와 마스킹된 요청을 전송한다. 검토 화면에서 Gemini와 로컬 규칙 중 어떤 방식으로 처리했는지 확인할 수 있다. 서버는 실행 가능한 검토 결과를 메모리에 최대 5분간 보관하며 승인 시 한 번만 사용한다.

Ollama 설정은 아래 문서 전용 API와 선택 실행 프로필에 필요하다.

- **동시 홀딩과 캐시 부하.** 새 계정에 2,403크레딧을 넣고 그 UUID를 `RACE_USER_ID`로 지정한 다음 `k6 run load-tests/concurrency.js`를 실행한다. 승인 한 건과 나머지 402를 검증한다. 잔액이 있는 별도 계정 두 개를 `NO_CACHE_USER_ID`·`WARM_CACHE_USER_ID`로 설정해 `k6 run load-tests/cache.js`를 실행하면 캐시 워밍 후 WireMock 추가 호출을 비교한다.
- **Ollama 문서 검토.** `docker compose --profile ollama up -d ollama`로 실행한 뒤 `docker compose --profile ollama exec ollama ollama pull qwen2.5:7b`로 모델을 준비한다. `POST /v1/chat/privacy/document-preview`에 `X-User-Id`와 `{"text":"..." }`를 보낸다. 실모델 평가는 `RUN_OLLAMA_PRIVACY_EVALUATION=true`를 지정한 뒤 `./gradlew test --tests '*LocalDocumentPrivacyEvaluationTest' --rerun-tasks`로 실행한다.
- **Ollama 폴백과 임베딩.** `qwen2.5:0.5b`와 `nomic-embed-text`를 준비한 후 Spring `ollama` 프로필을 켜면 `gateway` 폴백과 캐시 임베딩에서 사용한다. [모델과 주소 설정](src/main/resources/application.yml)과 [선택 프로필](src/main/resources/application-ollama.yml)을 참고한다.
- **ACK와 장애 복구.** 신뢰된 프로젝트의 SSE 요청은 `X-Settlement-Mode: client-ack`를 지정하고 `POST /v1/chat/completions/{requestId}/ack`로 수신을 보고할 수 있다. [정산 장애 대응](docs/settlement-recovery.md)에 격리 장애 주입과 대사 검증 절차가 있다.

</details>

[MIT License](LICENSE)
