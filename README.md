# llm-ledger

**[포트폴리오 PDF 보기 · 4쪽](docs/llm-ledger-portfolio.pdf)**  ·  [사내 Agent 연동](#사내-agent-연동)  ·  [실행 방법](#기본-실행)

서버 없이도 PDF에서 배포 체크리스트와 환불 안내 문자의 입력, Gemini 검토 결과, 예상 비용을 실제 화면으로 비교할 수 있다.

## 1. 한 줄 요약

**사용자의 요청을 검토해 실행할 프롬프트와 예상 비용을 보여주고, 승인 후에는 실제 사용량으로 크레딧을 정산하는 LLM 게이트웨이다.**

## 2. 해결 과제

- **민감정보가 외부로 전송될 위험**을 줄이기 위해 Java가 먼저 전화번호, 이메일, 계좌번호 등 탐지한 값을 가린다. Gemini를 사용하면 마스킹된 메시지와 [시스템 프롬프트](src/main/resources/prompts/compiler-v3.txt)가 Google에 전송된다.
- **모호한 요청으로 생기는 재작업**을 줄이기 위해 주제나 원문이 없으면 보완 질문을 제시한다. 실행할 수 있는 요청은 조건을 보강하거나 군더더기를 줄인다.
- **실행 전 비용과 실제 청구액**을 구분한다. 검토 단계에서 입력 토큰과 출력 상한으로 견적을 비교한다. 승인한 뒤에만 실행 크레딧을 예약하고, 응답 종료나 연결 중단 시 사용량에 따라 한 번만 정산한다.

### 실제 검토에서 달라진 점

| 요청 | 입력 토큰 | 출력 상한 | 예상 크레딧 | 예상 절감률 |
| --- | ---: | ---: | ---: | ---: |
| 개발·QA 배포 체크리스트 | 132 → 154 | 800 → 300 | 8,330,000 → 3,385,000 | 59.4% |
| 고객 환불 안내 문자 | 106 → 162 | 800 → 300 | 8,265,000 → 3,405,000 | 58.8% |

표의 값은 2026-12-15 웹 화면에서 Gemini API로 검토한 두 요청의 **동일 모델 비교 견적**이다. `OPT_2`에 표시된 `gpt-4o` 예시 단가를 사용했다. Gemini 검토 API 사용량은 Google 프로젝트에서 별도로 집계되며 이 견적에 포함되지 않는다. 두 사례 모두 승인 실행 전의 결과이므로 실제 청구액이나 평균 절감률로 해석할 수 없다.

## 3. 검토와 실행의 2-Phase 흐름

```mermaid
sequenceDiagram
    actor User as 사용자 또는 Agent
    participant GW as WebFlux 게이트웨이
    participant Compiler as Gemini API
    participant Redis
    participant PG as PostgreSQL·pgvector
    participant Model as WireMock 또는 실행 모델
    rect rgb(239, 247, 255)
        Note over User,GW: Phase 1 · 실행 전 검토
        alt 웹 화면의 요청 검토
            User->>GW: POST /v1/chat/completions + 검토 헤더
            GW->>GW: Java 민감정보 마스킹
            opt GEMINI_API_KEY 설정
                GW->>Compiler: 시스템 지침과 마스킹된 입력
                Compiler-->>GW: 검토 결과 또는 호출 실패
            end
            GW->>GW: 응답 검증, 필요 시 로컬 처리, 비용 비교
            GW-->>User: 보완 질문 또는 검토한 프롬프트와 예상 비용
        else 로컬 견적 및 모델 선택
            User->>GW: POST /v1/chat/analyze
            GW->>GW: 로컬 마스킹과 최적화
            GW->>PG: 사용자별 최근 유사 이력 조회
            GW->>Redis: 견적 저장, TTL 300초
            GW-->>User: quoteId, 최적화 프롬프트, 실행 옵션
        end
    end
    rect rgb(238, 252, 245)
        Note over User,Redis: Phase 2 · 승인한 요청만 실행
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

### 사내 Agent 연동

모든 요청에 사용자 UUID를 `X-User-Id`로 전달한다. 프로젝트 인증을 켠 경우 Agent 서버가 HTTPS로 `Authorization: Bearer …`를 추가한다. 프로젝트 인증 토큰과 Gemini API 키는 각각 서버에서 관리한다.

| 필요한 기능 | 요청 경로 | 다음 동작 |
| --- | --- | --- |
| 실행용 프롬프트나 보완 질문만 받기 | `POST /v1/chat/analyze?format=compiler-v3` | `status`에 따라 질문 또는 프롬프트를 표시한다. 이 응답에는 `quoteId`와 비용표가 없다. |
| 웹 화면과 같은 검토·승인 흐름 | `POST /v1/chat/completions`에 검토 헤더 추가 | 검토한 프롬프트와 비용을 사용자에게 보여 준 뒤 같은 서버에서 승인한다. |
| 로컬 견적과 모델 선택 | `POST /v1/chat/analyze` | Gemini를 호출하지 않는다. 실행 요청에 원래 모델·메시지·`max_tokens`와 `quoteId`, `selectedOptionId`를 전달한다. |

**웹 검토와 승인에 필요한 헤더**

1. 검토할 때 요청별 UUID를 `Idempotency-Key`에 넣고 `X-Review-Only: true`, `X-Optimize-Reviewed: true`를 함께 보낸다. 본문은 사용자 메시지 한 건으로 구성한다.
2. `feedback`의 `COMPILER_SOURCE`로 `GEMINI` 또는 `LOCAL_FALLBACK`을 확인한다. 보완 질문이 있으면 입력을 수정해 다시 검토한다. 실행할 수 있는 경우 `maskedInput`, `costComparison`, `estimatedHoldCredits`를 표시한다.
3. 사용자가 승인하면 동일한 본문과 사용자·요청 ID로 `X-Optimize-Reviewed: true`를 유지하고 `X-Review-Only`만 뺀다. 검토가 HTTP 428이면 승인 시 `review.approvalId`를 `X-Privacy-Approval`로 전달한다.
4. 서버는 검토한 가명본과 출력 상한을 메모리에 최대 5분 보관한다. 승인 시 한 번만 쓰며 Gemini를 다시 호출하지 않는다. 검토 결과가 만료됐거나 서버가 재시작됐다면 다시 검토한다.

## 4. 로컬에서 확인한 API 입출력

### Gemini 검토와 보완 질문

2026-12-15에 `gemini-3.5-flash-lite`를 검토 모델로 설정한 로컬 서버에서 `POST /v1/chat/analyze?format=compiler-v3`를 호출했다. 두 요청에 모두 `X-User-Id` 헤더와 `Content-Type: application/json`을 사용했다. 본문의 `model`은 비용 비교 대상이다.

**작업과 대상이 명확한 경우** — 요청과 HTTP 200 응답

```json
{"model":"gpt-4o","max_tokens":800,"prompt":"풍력 발전과 태양광 발전의 차이를 설명해줘."}
```

```json
{
  "status": "COMPLETED",
  "detected_intent": "풍력 발전과 태양광 발전의 차이 비교 분석",
  "applied_rules": [
    "MODE_2",
    "PII masking completed",
    "Output format and length constraints added"
  ],
  "clarification_questions": [],
  "optimized_prompt": "# Role\n신재생에너지 전문가\n\n# Task\n풍력 발전과 태양광 발전의 차이점 비교 분석\n\n# Constraints\n- 서론과 결론 생략\n- 마크다운 표 형식으로 출력\n- 항목별 요약은 3줄 이내로 제한"
}
```

**문체만 있고 주제가 없는 경우** — 요청과 HTTP 200 응답

```json
{"model":"gpt-4o","max_tokens":800,"prompt":"딱딱하지 않게 써줘."}
```

```json
{
  "status": "NEED_CLARIFICATION",
  "detected_intent": "문체 변경 요청에 대한 정보 보완",
  "applied_rules": [
    "MODE_1",
    "대상 내용 및 작업 범위 누락 확인",
    "정보 보완을 위한 질문 생성"
  ],
  "clarification_questions": [
    "어떤 내용의 텍스트 또는 문서 작성을 요청하시는지 대상과 주제를 알려주십시오.",
    "원하시는 글의 분량과 구체적인 출력 형식을 지정하여 주십시오."
  ],
  "optimized_prompt": null
}
```

`MODE_1`은 정보 보완, `MODE_2`는 조건 보강, `MODE_3`는 의미 압축이다. 같은 입력도 생성 결과가 달라질 수 있다. PDF의 환불 예시에서는 원문에 없는 ‘환불 처리 완료’가 생성됐다. 마스킹된 항목과 함께 기한·금액·처리 상태를 원문과 비교한 뒤 승인해야 한다.

### 기본 분석 API의 로컬 견적

아래 견적과 정산 기록은 2026-12-14 로컬 환경에서 확인한 응답의 일부다. 당시 환경은 WSL PostgreSQL 18.7과 pgvector 0.8.1, Redis, WireMock 3.13.1이었다. [기본 Compose 구성](docker-compose.yml)은 PostgreSQL 16을 사용한다.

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

### WireMock 실행과 정산 조회

| 실제 로컬 호출 | 관측한 응답 |
| --- | --- |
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
| 코드나 인용이 섞이면 인사말도 그대로 남음 | 로컬 규칙은 코드 블록을 분리해 자연어만 정리한다. Gemini 응답은 보호된 코드와 마스킹 태그가 유지됐는지 검사한다. | `PromptOptimizerGeneralizationTest`에서 코드 원문과 요구 조건 보존을 검증한다. |
| 입력이 늘어난 요청에서 절감 여부를 판단하기 어려움 | 원본과 옵션별로 입력과 출력 상한에 각각 단가를 적용한다. 비용이 증가하면 적용을 보류한다. | 배포 사례에서 입력 비용은 55,000크레딧 늘고 출력 비용 상한은 5,000,000크레딧 줄었다. `GeminiCompilerClientTest`는 견적을 초과하는 경우도 검증한다. |
| SSE 취소와 오류 경합에서 중복 정산이나 홀딩 누락 위험 | `Flux.usingWhen`과 `AtomicBoolean`으로 종료 처리를 모으고 예약 응답 전 취소를 처리한다. | `StreamingSettlementTest`에서 취소·오류 경합을 검증한다. Redis와 PostgreSQL을 포함한 경우는 `GatewayContainersTest`에 있다. |
| PostgreSQL 적재에 실패하면 원장 기록이 늦어짐 | 아웃박스를 재시도하고 실패 건을 Redis Stream의 DLQ로 격리한다. 복구한 이벤트는 동일 요청 ID로 적재한다. | 2026-12-14 로컬 검증에서 정상 요청의 `RECORDED`와 대사 `MATCHED`를 확인했다. 장애 주입과 재처리 시나리오는 `GatewayContainersTest`와 [정산 장애 대응 가이드](docs/settlement-recovery.md)에 있다. |

## 7. 로컬 실행과 테스트 검증

### 기본 실행

JDK 25와 Docker Compose를 준비한다. PowerShell에서 저장소 루트로 이동한 뒤 아래 명령으로 의존 서비스와 시연 계정을 준비한다.

```powershell
docker compose up -d --wait postgres redis wiremock
docker compose exec postgres psql -U gateway -d gateway -c "INSERT INTO user_credits (user_id, balance_credits) VALUES ('00000000-0000-4000-8000-000000000002', 1000000) ON CONFLICT DO NOTHING;"
```

**검토 방식은 서버 시작 전에 선택한다.** 두 경우 모두 기본 승인 실행은 WireMock을 사용한다.

- **외부 모델 호출 없이 로컬 검토**를 하려면 `GEMINI_API_KEY`가 없는 프로세스에서 실행한다. Windows에 이미 등록했다면 새 PowerShell 창에서 `$env:GEMINI_API_KEY = $null`로 해당 창에서만 해제할 수 있다.
- **Gemini 검토**를 하려면 게이트웨이 프로세스에 `GEMINI_API_KEY`를 제공한다. 키를 저장소, 브라우저 또는 Agent 요청 본문에 넣지 않는다. [설정 파일](src/main/resources/application.yml)의 기본 모델은 `gemini-2.5-flash`다. 이번 검증에서는 기본 주소가 HTTP 404를 반환해 아래와 같이 서버 환경 변수로 모델 주소를 바꿨다.

```powershell
# PDF와 같은 Gemini 검토 모델을 사용할 때만 설정
$env:GEMINI_API_URL = 'https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash-lite:generateContent'
```

선택한 환경에서 Windows는 `.\gradlew.bat bootRun`, macOS와 Linux는 `./gradlew bootRun`으로 실행한다. 서버가 시작되면 기본 포트 `8080`의 `/actuator/health`에서 `UP`을 확인하고 같은 서버의 `/privacy-chat/index.html`을 연다. 포트는 `SERVER_PORT`로 변경할 수 있다. 새 데이터 볼륨에는 [초기 DDL](infra/postgres/001-init.sql)이 적용된다.

### 화면에서 확인하기

1. **예시 불러오기**를 누르면 WebFlux SSE 연결 종료 시 Redis 환불이 중복되는 사례가 입력된다. 기존 검토는 취소되고 입력 내용은 교체된다. 이 단계에서는 서버에 요청을 보내지 않는다. PDF의 배포 체크리스트를 재현하려면 4쪽의 원문을 직접 붙여 넣는다.
2. **요청 검토**를 누르면 ‘적용된 최적화 내역’에서 처리 방식을 확인할 수 있다. 민트색은 Gemini API, 노란색은 로컬 규칙이다. 키가 없거나 시간 초과·호출 오류·응답 검증 실패가 발생하면 로컬로 전환한다. 로컬로 전환돼도 이미 Google에 요청이 전송됐을 수 있다.
3. 보완 질문이 나오면 필요한 내용을 입력하고 다시 검토한다. 검토가 완료되면 프롬프트와 가려진 정보를 읽고, 같은 모델의 변화는 **OPT_2**에서 확인한다. **예상 최대 크레딧**은 시연 실행용 예약 예상액으로 모델별 비용표와 단가가 다르다.
4. **승인 후 실행** 또는 **가명 처리 후 실행**을 선택하면 검토한 요청으로 WireMock 응답과 정산 내역을 확인할 수 있다. 비용 비교까지만 확인하려면 승인할 필요가 없다.

아래 명령은 검토를 생략하고 WireMock 실행과 정산 조회만 확인한다. 계정을 준비한 뒤 별도 PowerShell 창에서 실행한다.

```powershell
$base = 'http://127.0.0.1:8080'
$user = '00000000-0000-4000-8000-000000000002'
$id = [guid]::NewGuid().ToString()
$body = '{"model":"gateway","messages":[{"role":"user","content":"hello"}],"max_tokens":64,"stream":false,"cache":false}'
$body | curl.exe -sS -H "X-User-Id: $user" -H "Idempotency-Key: $id" -H 'Content-Type: application/json' --data-binary '@-' "$base/v1/chat/completions"
curl.exe -sS -H "X-User-Id: $user" "$base/v1/credits/$user/settlements/$id"
```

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

아래의 Ollama 문서 검토와 임베딩은 웹 프롬프트 검토와 별개의 선택 기능이다.

- **동시 홀딩과 캐시 부하.** 새 계정에 2,403크레딧을 넣고 그 UUID를 `RACE_USER_ID`로 지정한 다음 `k6 run load-tests/concurrency.js`를 실행한다. 승인 한 건과 나머지 402를 검증한다. 잔액이 있는 별도 계정 두 개를 `NO_CACHE_USER_ID`·`WARM_CACHE_USER_ID`로 설정해 `k6 run load-tests/cache.js`를 실행하면 캐시 워밍 후 WireMock 추가 호출을 비교한다.
- **Ollama 문서 검토.** `docker compose --profile ollama up -d ollama`로 실행한 뒤 `docker compose --profile ollama exec ollama ollama pull qwen2.5:7b`로 모델을 준비한다. `POST /v1/chat/privacy/document-preview`에 `X-User-Id`와 `{"text":"..." }`를 보낸다. 실모델 평가는 `RUN_OLLAMA_PRIVACY_EVALUATION=true`를 지정한 뒤 `./gradlew test --tests '*LocalDocumentPrivacyEvaluationTest' --rerun-tasks`로 실행한다.
- **Ollama 폴백과 임베딩.** `qwen2.5:0.5b`와 `nomic-embed-text`를 준비한 후 Spring `ollama` 프로필을 켜면 `gateway` 폴백과 캐시 임베딩에서 사용한다. [모델과 주소 설정](src/main/resources/application.yml)과 [선택 프로필](src/main/resources/application-ollama.yml)을 참고한다.
- **ACK와 장애 복구.** 신뢰된 프로젝트의 SSE 요청은 `X-Settlement-Mode: client-ack`를 지정하고 `POST /v1/chat/completions/{requestId}/ack`로 수신을 보고할 수 있다. [정산 장애 대응](docs/settlement-recovery.md)에 격리 장애 주입과 대사 검증 절차가 있다.

</details>

[MIT License](LICENSE)
