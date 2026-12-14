# 🛡️ llm-ledger

**llm-ledger는 AI Agent에 요청을 보내기 전에 전달할 메시지와 예상 비용을 검토하는 게이트웨이다.** 사용자가 입력한 메시지를 정리하고, 감지한 민감정보를 가명으로 바꾸고, 적용할 출력 상한과 예상 비용을 보여준다. 사용자가 승인하면 요청을 실행하고 모델 사용량과 크레딧 정산을 기록한다.

## AI 요청 검토 시연

[AI 요청 검토 화면](http://localhost:8080/privacy-chat/index.html)은 [로컬 실행](#로컬-실행)을 마치면 열 수 있다. 테스트 계정이 설정되어 있으며 승인 실행은 WireMock 테스트 응답을 사용한다.

1. **메시지 입력.** 왼쪽 **Agent에 보낼 메시지**에서 직접 입력하거나 **예시 불러오기**로 WebFlux SSE 중복 환불 사례를 불러온다.
2. **요청 검토.** 왼쪽 아래에서 원본의 **검토 전 예상 비용**을, 오른쪽 **최적화 프롬프트**에서 Agent로 보낼 메시지와 **검토 후 예상 비용**을 확인한다. 검토는 Java 규칙과 로컬 토크나이저로 처리하며 이 단계의 크레딧 사용은 0이다.
3. **승인 후 실행.** 검토한 입력을 실행하고, 원장 기록이 완료되면 **크레딧 정산**에서 테스트 계정의 청구액·반환액·사용 가능 잔액을 확인한다. 민감정보가 있으면 실행 버튼이 **가명 처리 후 실행**으로 표시된다. 입력을 수정했으면 **요청 검토**를 다시 눌러 새 결과를 확인한다.

### 화면의 비용 읽는 법

| 화면 표시 | 의미 |
| --- | --- | --- |
| 검토 전·후 예상 비용 | 원본과 최적화 요청을 예시 모델 단가로 비교한다. 입력 토큰과 출력 상한을 사용해 합계와 예상 절감률을 계산한다. `OPT_1`은 모델과 프롬프트를 바꾸는 옵션이고 `OPT_2`는 프롬프트만 바꾸는 옵션이다. 경량 모델 전환 기준을 충족하지 않으면 `OPT_1`은 선택 불가로 표시된다. |
| 예상 최대 크레딧 | 시연에서 승인 실행을 시작할 때 테스트 계정에 예약할 최대 크레딧이다. |
| 크레딧 정산 | 실행이 끝난 뒤 확정된 청구액과 예약분에서 반환된 크레딧이다. 예상 절감액은 검토 시점의 비교 표에서 확인한다. |

시연 화면의 승인 버튼은 기본 `gateway` 경로에서 실행한다. 견적에서 모델 옵션을 선택해 실행하는 방법은 [모델 견적 선택 및 실행](#모델-견적-선택-및-실행)을 참고한다.

민감정보 처리를 확인하려면 `고객명: 홍길동, 결제액 125,000원을 요약해 줘.`를 입력하고 **요청 검토**를 누른다. 미리보기에는 `고객명: <NAME_1>`과 결제액이 표시된다. **민감정보 항목별 처리**에서 가명 유지·제외·대체를 선택하고 **가명본 편집**으로 메시지에 적용할 수 있다.

## 로컬 실행

Git, JDK 25, Docker Compose가 필요하다. Docker를 실행한 뒤 PowerShell에서 다음 명령을 실행한다. 이미 저장소를 내려받았다면 프로젝트 폴더에서 `git pull --ff-only`로 갱신하고 `docker compose`부터 실행한다.

```powershell
git clone https://github.com/gyull1box/llm-ledger.git
cd llm-ledger
docker compose up -d --wait
docker compose exec postgres psql -U gateway -d gateway -c "INSERT INTO user_credits (user_id, balance_credits) VALUES ('00000000-0000-4000-8000-000000000001', 10000), ('00000000-0000-4000-8000-000000000002', 1000000) ON CONFLICT DO NOTHING;"
.\gradlew.bat bootRun
```

기본 시연에는 PostgreSQL·pgvector, Redis, WireMock을 사용한다. 계정 생성 명령을 다시 실행해도 기존 잔액은 유지된다. macOS와 Linux에서는 마지막 명령을 `./gradlew bootRun`으로 실행한다. [게이트웨이 상태](http://127.0.0.1:8080/actuator/health)가 `UP`이면 [AI 요청 검토 화면](http://localhost:8080/privacy-chat/index.html)을 연다.

## 해결하는 문제

- 불필요한 인사말, 중복된 배경, 모호한 분량 지시가 입력 토큰을 늘리고 재질문을 유발한다.
- 고객 연락처, 계좌번호, 사내 API 키를 프롬프트에 입력하면 외부 모델로 전송될 수 있다.
- 단순 요약이나 형식 변환에 고비용 모델을 사용하면 실행 비용이 늘어난다.
- SSE 스트리밍 중 연결이 끊기거나 타임아웃이 발생하면 그때까지 전달한 청크와 홀딩한 크레딧을 정산해야 한다.
- 모델의 지연과 429·5xx가 후속 요청에 영향을 줄 수 있다. WebFlux 스트리밍과 Resilience4j의 타임아웃·폴백으로 영향 범위를 제한한다.

## 사전 진단부터 승인 정산까지

**현재 제공 기능** · 비용 0원 규칙 기반 진단, 프롬프트 구조화, 작업 복잡도 기반 모델 견적, 승인 실행, 통합 크레딧 정산과 원장 장애 복구.

**보안 게이트** · 규칙 기반 PII 마스킹과 분할 SSE 복원을 제공한다. 만료 홀딩 자동 회수와 관리자 잔액 대사를 제공하며, 설정으로 잔액 보정을 활성화할 수 있다.

```mermaid
sequenceDiagram
    autonumber
    actor User as 사용자
    participant GW as llm-ledger WebFlux
    participant PG as PostgreSQL pgvector 및 원장
    participant RD as Redis Lua 및 견적
    participant LLM as WireMock 또는 로컬 모델

    rect rgb(240, 248, 255)
        Note over User,RD: Step B · 비용 0원 진단 및 견적
        User->>GW: POST /v1/chat/analyze
        GW->>PG: 사용자 범위 유사 이력 조회 (코사인 ≥ 0.90)
        GW->>GW: 규칙 기반 압축, 모호성 탐지, 슬롯 재배열
        GW->>RD: quote:{quoteId} 저장 (TTL 300초)
        GW-->>User: 구조화 프롬프트, 피드백, 절감 견적
    end
    rect rgb(245, 255, 245)
        Note over User,LLM: 실행 및 정산 · 승인된 견적의 모델과 단가 적용
        User->>GW: POST /v1/chat/completions
        opt 견적 연결
            GW->>RD: 견적 조회 및 승인 여부 반영
        end
        GW->>RD: Lua 원자적 선홀딩
        alt 잔액 부족
            GW-->>User: 402 Payment Required
        else 잔액 충분
            GW->>PG: 실행 캐시 조회 (코사인 ≥ 0.92)
            alt 캐시 적중
                PG-->>GW: 캐시된 응답
                GW-->>User: 응답 전송
            else 캐시 미적중
                GW->>LLM: 타임아웃·서킷 브레이커를 적용한 호출
                loop 스트리밍 청크
                    LLM-->>GW: 청크
                    GW-->>User: SSE 전달 및 토큰 누적
                end
            end
            Note over GW,PG: 완료, 취소, 오류 중 한 번 정산
            GW->>RD: 미사용 크레딧 반환 및 연결된 견적 삭제
            GW->>PG: 비동기 멱등 원장 적재
        end
    end
```

### 프롬프트 재배열 예시

> 너무 길지 않게 해줘. 표로 정리해줘. 신규 고객 상담 AI 배포 체크리스트 만들어줘. 기존 검색 인덱스 작업과의 충돌을 확인해줘. 운영팀과 QA팀이 볼거야.

- `MISSING_CONSTRAINTS`는 “너무 길지 않게”를 감지하고 “핵심 10개 항목 이내”를 제안한다.
- `CONTEXT_REORDERED`는 흩어진 내용을 요청 목적과 결과물의 대상 독자, 핵심 제약사항, 출력 형식 순으로 정리했음을 알린다.

```markdown
### 1. 목적 및 대상
- 신규 고객 상담 AI 배포 체크리스트 만들어줘.
- 운영팀과 QA팀이 볼거야.

### 2. 핵심 제약사항
- 기존 검색 인덱스 작업과의 충돌을 확인해줘.

### 3. 출력 형식
- 핵심 10개 항목 이내로 작성해줘.
- 표로 정리해줘.
```

이 예시에서 출력 상한이 1,500에서 800토큰으로 낮아지면 **출력 토큰 상한은 46.7% 감소**한다. 전체 홀딩액은 입력 토큰 추정치와 단가에도 영향을 받는다.

### 진단 API 실행

서버와 Compose 인프라가 실행 중일 때 PowerShell에서 진단 견적을 요청한다.

```powershell
$userId = '00000000-0000-4000-8000-000000000001'
$body = @{
    prompt = '너무 길지 않게 해줘. 표로 정리해줘. 신규 고객 상담 AI 배포 체크리스트 만들어줘. 기존 검색 인덱스 작업과의 충돌을 확인해줘. 운영팀과 QA팀이 볼거야.'
    max_tokens = 1500
} | ConvertTo-Json -Compress
Invoke-RestMethod -Method Post -Uri http://127.0.0.1:8080/v1/chat/analyze `
    -Headers @{ 'X-User-Id' = $userId } -ContentType 'application/json; charset=utf-8' `
    -Body ([Text.Encoding]::UTF8.GetBytes($body))
```

응답의 `quoteId`와 구조화 프롬프트, 피드백, 토큰 상한 및 추정 절감량을 확인한다. 코드 펜스가 있는 입력은 자연어 부분을 정리하고 원본 코드 블록을 `### 대상 코드`에 원래 순서대로 넣는다. 이미 명확한 단문이거나 구조화하면 예상 비용이 늘어나는 경우에는 원래 입력과 출력 상한을 유지하며 `ALREADY_OPTIMIZED`를 반환한다. 견적은 Redis에 300초 동안 저장된다. 유사 이력 경고는 최근 하루 동안의 만료되지 않은 사용자별 로컬 해시 캐시를 조회한다. 승인 실행은 [모델 견적 선택 예제](#모델-견적-선택-및-실행)를 참고한다.


## SSE 수신 확인 정산

인증을 활성화한 환경에서 `gateway.settlement.ack-projects`에 신뢰된 프로젝트 ID를 쉼표로 구분해 등록한다. 해당 프로젝트는 `POST /v1/chat/completions`에 `X-Settlement-Mode: client-ack`와 `"stream": true`를 지정할 수 있다. 일반 요청에는 기존 전달 기준이 적용된다.

출력과 종료 청크의 JSON에는 `sequence`와 `receipt`가 포함된다. 순서대로 처리한 마지막 청크의 두 값을 같은 Bearer 토큰으로 `POST /v1/chat/completions/{requestId}/ack`에 보내면 204를 반환한다. `requestId`에는 처음 보낸 `Idempotency-Key` UUID를 사용한다. `[DONE]`은 스트림 종료 표시다.

최종 ACK는 정상 완료 사용량을 확정한다. 연결이 끊기거나 최종 ACK가 없으면 대기 시간 뒤 확인된 출력 요금만 청구한다. 기본 대기 시간은 15초이며 `gateway.settlement.ack-wait`로 조정할 수 있다. 미확인 이벤트가 32개 쌓이면 추가 발급을 대기한다.

## 보안 마스킹과 원장 대사

다이어그램은 PII 마스킹과 복원, 관리자 원장 대사 흐름을 함께 보여준다.

```mermaid
sequenceDiagram
    actor App as LLM을 사용하는 애플리케이션
    participant GW as llm-ledger
    participant RD as Redis
    participant LLM as 외부 LLM
    participant PG as PostgreSQL

    App->>GW: POST /v1/chat/analyze
    GW->>GW: 민감정보 탐지와 마스킹 미리보기 생성
    GW-->>App: PII 경고, 구조화 프롬프트, 모델 선택 견적
    App->>GW: POST /v1/chat/completions
    opt 민감정보 탐지
        GW-->>App: 428과 가명 처리 미리보기
        App->>GW: 승인 값과 동일 요청 재전송
    end
    GW->>RD: 크레딧 홀딩 및 만료 시각 등록
    GW->>LLM: 마스킹한 프롬프트
    LLM-->>GW: "<PHO" 청크
    LLM-->>GW: "NE_1>" 청크
    GW-->>App: 요청 범위 매핑으로 복원한 SSE
    GW->>RD: 사용량 정산 및 차액 환불
    GW->>PG: 멱등 원장 기록
    opt 관리자 대사 요청
        GW->>RD: Redis 잔액과 처리 중인 정산 확인
        GW->>PG: 확정 원장과 비교한 결과를 감사 로그에 기록
    end
```

- **비용 0원 PII 마스킹.** Java 규칙으로 전화번호, 이메일, 주민등록번호, 계좌번호, `sk-…` 유형 키를 탐지한다. 진단에서 `PII_MASKED_WARNING`과 마스킹 미리보기를 제공하고, 모델 호출 전 일치하는 값을 `<PHONE_1>` 등의 플레이스홀더로 바꾼다. 규칙에 등록된 패턴을 탐지 대상으로 삼는다.
- **청크 경계 복원.** 플레이스홀더가 여러 SSE 청크로 나뉘면 완성될 때까지 접두어를 버퍼링한다. 현재 요청에 발급한 플레이스홀더만 복원하며 완료·취소·오류 때 요청 메모리의 매핑을 폐기한다. 업스트림 사용량은 마스킹 요청과 공급자 응답을 기준으로 계산하고, 복원으로 늘어난 문자열은 별도 토큰으로 청구하지 않는다.
- **만료 홀딩 회수.** 새 홀딩은 `hold:expirations`에 기록하고, 이전 `billing:deadlines`에 남은 홀딩도 회수한다. 부분 사용량 없이 전액을 반환하면 `EXPIRED_RECLAIMED`를 원장에 기록한다. 사용량 체크포인트가 남아 있으면 기존 부분 정산 경로를 적용한다.
- **원장 대사 및 선택적 보정.** 관리자 전용 `POST /v1/admin/reconcile/{userId}`는 PostgreSQL 원장 기준 잔액과 Redis 잔액을 대조한다. `GATEWAY_RECONCILIATION_ADMIN_TOKEN_SHA256`에 별도 관리자 Bearer 토큰의 소문자 SHA-256 해시를 설정한다. 토큰은 32바이트 난수를 패딩 없는 Base64URL로 인코딩한 값이다. 기본 동작은 불일치를 `reconciliation_audit_log`에 기록하는 감사다. `GATEWAY_RECONCILIATION_REPAIR_ENABLED=true`로 설정하면 만료 인덱스, 아웃박스와 복구 큐가 모두 비어 있고 Redis 관측 이후 잔액 변경이 없을 때 보정한다.

대사는 `user_credits.initial_credits`에서 확정 원장 차감액을 합산해 뺀다. 기존 볼륨은 `005` 적용 후 `infra/postgres/006-initial-credit-baseline.sql`을 같은 방식으로 적용한다. 마이그레이션은 기존 PostgreSQL 잔액과 확정 차감 합계로 초기 지급액을 한 번 역산한다.

`GATEWAY_RECONCILIATION_WORKER_ENABLED=true`로 주기 대사를 켤 수 있다. 기본 주기는 30초이며 `GATEWAY_RECONCILIATION_WORKER_DELAY`로 조정한다. 워커는 Redis에 이미 생성된 지갑을 배치로 점검하며, 홀딩이나 미처리 정산이 있으면 점검을 보류한다. 워커의 자동 보정도 `GATEWAY_RECONCILIATION_REPAIR_ENABLED` 설정을 따른다.


진단에서 PII를 발견하면 `maskedPromptPreview`를 반환하고, 견적에 저장하는 프롬프트와 실행 옵션도 마스킹한다. 견적 실행 시 호출자는 처음 제출한 원본 프롬프트를 다시 보내야 한다. 민감정보가 감지된 실행은 응답 캐시 사용을 건너뛴다.

시연 화면에서는 계좌 대조나 본인 확인을 내부에서 마친 뒤 **내부 확인 결과**를 대체 정보로 선택할 수 있다. 예를 들어 계좌번호 대신 `내부 대조 결과 일치`를 적용한다. 승인 만료 시각은 미리보기에 표시되며, 만료된 승인으로 실행을 요청하면 새 미리보기를 받는다.

WireMock 통합 테스트는 공급자에게 전화번호와 이메일 대신 플레이스홀더가 전달되고, 분할된 SSE 응답이 복원된 뒤에도 기존 단가로 정산되는지 검증한다.

기존 로컬 PostgreSQL 볼륨에는 Step A 스키마를 적용한다. 새 볼륨은 초기 DDL을 사용한다.

```powershell
Get-Content -Raw infra/postgres/005-settlement-reconciliation.sql |
    docker compose exec -T postgres psql -v ON_ERROR_STOP=1 -U gateway -d gateway
```

## 설계 트레이드오프

| 설계 | 선택 | 트레이드오프 |
| --- | --- | --- |
| 프롬프트 진단 | Java 25 규칙, 로컬 토크나이저, pgvector | 추가 생성 API 요금 없이 동작한다. 규칙에 없는 표현이나 복합 의도에는 탐지 범위가 제한된다. |
| 선홀딩과 정산 | 동기 AOF Redis, Lua, 비동기 원장 | DB 락을 스트리밍 동안 잡지 않고 잔액 변경을 원자화한다. PostgreSQL 원장에 반영되기까지 릴레이 지연이 발생한다. |
| 응답 중계 | WebFlux와 Netty, Resilience4j | 적은 스레드로 SSE를 중계하고 첫 출력 전 장애에 폴백한다. 첫 출력 이후 장애는 부분 정산한다. |
| 벡터 저장 | PostgreSQL 16, R2DBC, pgvector 0.8.1 | 별도 벡터 DB를 운영할 필요가 없다. 정확 유사도 조회 비용은 사용자별 조회 범위에 비례한다. |

## 테스트 시나리오

`./gradlew test` 또는 Windows의 `.\gradlew.bat test`로 실행한다. Redis·PostgreSQL·WireMock을 띄우는 Testcontainers 통합 테스트에는 Docker가 필요하다.

### 요청 검토에서 개선한 동작과 검증 방법

| 개선한 동작 | 검증 내용 |
| --- | --- |
| 코드가 섞인 요청 정리 | `PromptOptimizerGeneralizationTest`에서 NPE 예시의 인사말 삭제와 목적·제약·출력 형식 구성을 확인한다. 여러 코드 블록의 순서, 들여쓰기, CRLF와 LF, 특수문자도 원문과 비교한다. |
| 짧거나 이미 명확한 요청의 비용 보호 | `PromptAnalysisControllerTest`에서 온보딩, 회의록, SQL, 오류 분석, 사과 메일, Redis 캐시 등 여섯 입력을 800토큰과 50토큰 상한으로 검증한다. 50토큰으로 제한한 경우 원본 복귀와 절감 0크레딧을 확인한다. `PromptOptimizerGeneralizationTest`는 비용이 1크레딧만 증가해도 복귀하는 경우와 더 비싼 경량 모델을 제외하는 경우를 확인한다. |
| 민감정보와 필수 조건 보존 | CS 환불 예시에서 이름·연락처·계좌번호의 마스킹과 영업일 기준 처리 기한을 함께 검증한다. 결제 요약처럼 이미 명확한 단문은 원문과 출력 상한을 유지한다. |
| 요청 의도와 비교 대상 추출 | NPE·중복 환불은 원인 분석으로, Saga·Outbox 요청은 설계 및 코드 작성으로 분류한다. 기술 이름을 단순히 나열한 문장과 비교 의도가 명시된 문장을 각각 검증한다. |
| 검토 결과와 승인 실행 연결 | 분석 API 테스트에서 원본과 옵션별 예상 비용을 확인한다. `SelectedCompletionTest`는 선택한 견적의 모델과 프롬프트 사용, 거절 시 원본 실행, 타 사용자의 견적 사용 거부를 검증한다. |

로컬 브라우저에서는 NPE 예시를 실제로 입력해 **요청 검토** 후 인사말이 제거되고 **대상 코드**가 입력한 코드 블록과 일치하는 것을 확인했다. 검토가 열린 상태에서 메시지를 수정하면 기존 결과와 승인이 지워지고, 다시 검토할 수 있는 흐름도 확인했다.

### 게이트웨이 실행과 정산

| 시나리오 | 합격 기준 |
| --- | --- |
| 동시 홀딩 | 1,000 크레딧으로 800 크레딧 홀딩 20건을 요청하면 1건만 승인된다. API의 잔액 부족은 402다. |
| SSE 중간 취소 | 단가 1에서 2,000 크레딧을 홀딩하고 500토큰을 전달한 뒤 취소하면 500 크레딧을 청구하고 1,500 크레딧을 반환한다. |
| 폴백 단가 | WireMock으로 기본 모델에 오류 또는 지연을 주입하면 폴백 단가로 정산한다. |
| 승인 및 거절 | 구조화 요청의 홀딩과 `saved_tokens`를 검증한다. 거절하면 원본으로 과금하며 절감량은 0이다. |

2026-12-14 Windows 로컬 검증에서 78개가 통과했다. Docker 통합 24개와 실모델을 사용하는 선택 문서 평가 1개는 건너뛰었다. 성능 검증 명령과 실측 결과는 [k6 부하 테스트 재현](#phase-4-부하-테스트-재현)에 있다.

## 패키지 구조

```text
com.example.llmledger
├── LlmGatewayApplication
├── domain
│   ├── settlement        # 크레딧, 정산 상태와 이벤트, 단가 정책
│   └── cache             # 캐시 키, 범위, 적중 모델
├── application
│   ├── gateway           # 스트리밍 유스케이스 및 모델 선택
│   └── port              # 예약, 원장, 모델, 캐시의 인터페이스
└── adapter
    ├── in.web            # WebFlux 컨트롤러와 SSE 응답
    └── out
        ├── redis         # Lua 기반 크레딧 예약 및 반환
        ├── postgres      # 정산 원장 및 pgvector 검색
        └── llm           # Spring AI 모델 클라이언트 및 장애 제어
```

도메인은 Spring과 저장소에 의존하지 않는다. 애플리케이션 계층은 포트를 통해 외부 시스템에 접근하고, 어댑터가 포트를 구현한다. 각 하위 패키지는 해당 Phase에서 구현과 함께 추가한다.

## 선택 기능 설정

### 로컬 문서 검토 API

이력서나 자유문에서 간접 식별 단서를 찾으려면 Ollama와 문서 모델을 준비하고 `POST /v1/chat/privacy/document-preview`를 호출한다. 게이트웨이는 규칙으로 탐지한 직접 식별자를 먼저 가리고, Ollama가 반환한 후보를 바탕으로 문서를 가명 처리한다. 응답은 `text`에 담긴다.

```powershell
docker compose --profile ollama up -d ollama
docker compose --profile ollama exec ollama ollama pull qwen2.5:7b
Invoke-RestMethod http://127.0.0.1:11434/api/tags

$body = @{ text = '고객명: 홍길동. 125,000원 결제 상담 기록을 검토해 줘.' } | ConvertTo-Json -Compress
Invoke-RestMethod -Method Post -Uri http://127.0.0.1:8080/v1/chat/privacy/document-preview `
    -Headers @{ 'X-User-Id' = '00000000-0000-4000-8000-000000000002' } `
    -ContentType 'application/json; charset=utf-8' -Body ([Text.Encoding]::UTF8.GetBytes($body))
```

이미 [Ollama](https://ollama.com/download)를 직접 실행 중이면 Compose 명령 대신 `ollama pull qwen2.5:7b`로 모델을 받는다. 이 API는 기본 Spring 구성에서 사용 가능하며 고정된 루프백 주소 `127.0.0.1:11434`로 연결한다. 다른 로컬 문서 모델은 `GATEWAY_PRIVACY_DOCUMENT_MODEL`에 지정한다. 응답이 `503`이면 Ollama가 실행 중인지와 필요한 모델이 `/api/tags`에 표시되는지 확인한다.

`LocalDocumentPrivacyHttpTest`는 로컬 HTTP 스텁을 사용해 모델에 마스킹된 텍스트가 전달되는지, 응답 후보를 정확히 치환하는지, 잘못된 응답에 `503`을 반환하는지 검증한다. 설치한 `qwen2.5:7b`로 합성 문서를 평가하려면 다음을 실행한다.

```powershell
$env:RUN_OLLAMA_PRIVACY_EVALUATION = 'true'
.\gradlew.bat test --tests '*LocalDocumentPrivacyEvaluationTest' --rerun-tasks
Remove-Item Env:RUN_OLLAMA_PRIVACY_EVALUATION
```

### Ollama 폴백과 응답 캐시 임베딩

Compose의 `--profile ollama`는 Ollama 컨테이너를 실행한다. Spring의 `ollama` 프로필은 `gateway` 모델의 폴백과 응답 캐시 임베딩을 Ollama로 변경한다. 카탈로그에 등록된 모델의 폴백은 각 공급자의 실행 계획을 따르며, 캐시가 활성화된 요청은 같은 임베딩 설정을 사용한다. 진단 API의 유사 이력 조회는 사용자별 로컬 해시 캐시를 기준으로 한다.

아래는 Compose로 Ollama를 실행하는 예다. 네이티브 Ollama를 실행 중이면 컨테이너 시작을 건너뛰고 `ollama pull`로 두 모델을 내려받는다. 기존 게이트웨이가 실행 중이면 종료한 뒤 프로필을 적용해 시작한다.

```powershell
docker compose --profile ollama up -d ollama
docker compose --profile ollama exec ollama ollama pull qwen2.5:0.5b
docker compose --profile ollama exec ollama ollama pull nomic-embed-text
Invoke-RestMethod http://127.0.0.1:11434/api/tags
$env:SPRING_PROFILES_ACTIVE='ollama'
.\gradlew.bat bootRun
```

폴백과 임베딩이 사용할 주소는 `OLLAMA_BASE_URL`로, 모델은 각각 `OLLAMA_CHAT_MODEL`과 `GATEWAY_EMBEDDING_MODEL`로 바꿀 수 있다. 기본 구성으로 돌아가려면 게이트웨이를 종료하고 같은 PowerShell 창에서 `Remove-Item Env:SPRING_PROFILES_ACTIVE`를 실행한 뒤 다시 시작한다.

## 초기 스키마

- `user_credits`는 계정별 비음수 정수 크레딧을 보관한다.
- `settlement_ledger`는 요청 UUID 하나에 종료 정산 한 건을 허용한다. 요청 지문, 청구 경로, 단가 정책 버전, 토큰 수를 기록하며 PostgreSQL이 환불액을 계산한다. 크레딧과 토큰은 별도 단위다.
- `semantic_cache`는 사용자, 캐시 네임스페이스, 임베딩 모델로 조회 범위를 지정한다. 임베딩 계약은 1,536차원이며, 만료 인덱스와 HNSW 코사인 인덱스를 제공한다. Phase 3에서 0.92 판정에 근사 검색을 사용하면 적중 누락이 발생할 수 있으므로, 적중을 빠짐없이 찾아야 하는 경로에는 해당 범위 내 정확 검색이 필요하다.

초기 DDL은 PostgreSQL 데이터 볼륨이 비어 있을 때 실행된다.

## 폴백과 캐시 정산 검증

인프라와 최신 애플리케이션을 기동한 뒤 별도 PowerShell 창에서 계정을 생성하고 SSE를 호출한다. 기본 로컬 계정이 이미 있으면 잔액을 덮어쓰지 않는다. `X-User-Id`는 로컬 검증용 사용자 식별자다.

```powershell
docker compose exec postgres psql -U gateway -d gateway -c "INSERT INTO user_credits (user_id, balance_credits) VALUES ('00000000-0000-4000-8000-000000000001', 1000) ON CONFLICT DO NOTHING;"
$requestId = [guid]::NewGuid().ToString()
'{"model":"gateway","messages":[{"role":"user","content":"hello"}],"max_tokens":32,"stream":true}' |
    curl.exe -siN -H "Content-Type: application/json" -H "X-User-Id: 00000000-0000-4000-8000-000000000001" -H "Idempotency-Key: $requestId" --data-binary "@-" http://127.0.0.1:8080/v1/chat/completions
Invoke-RestMethod http://127.0.0.1:8080/v1/credits/00000000-0000-4000-8000-000000000001
docker compose exec postgres psql -U gateway -d gateway -c "SELECT status, billing_source, streamed_tokens, reserved_credits, charged_credits, released_credits FROM settlement_ledger WHERE idempotency_key = '$requestId';"
```

- 위 요청을 새 UUID로 반복하면 원장에 `CACHE_HIT`가 기록된다. 이 예제는 기본 단어 해시 임베딩을 사용한다.
- 프롬프트를 `phase3-rate-limit`, `phase3-server-error` 또는 `phase3-slow`로 바꾸고 `"cache":false`를 추가하면 WireMock의 429, 503, 2초 지연에 대해 `FALLBACK` 정산을 확인할 수 있다.
- `"stream":false`는 JSON 응답을 반환한다. 같은 UUID를 다시 제출하면 409, 현재 가용 잔액을 초과하면 402다. 라이브 스트림 중에는 첫 응답 이후의 장애에서 해당 SSE 연결을 종료하고 부분 정산한다.
- 단가는 토큰당 메인 3, 폴백 2, 캐시 1 크레딧이다. 홀딩은 프롬프트와 `max_tokens`를 가장 비싼 단가로 계산한다. 성공은 프롬프트와 출력 토큰을, 취소 또는 실패는 이미 응답 파이프라인에 넘긴 출력 토큰을 과금한다. 토큰 수는 게이트웨이의 JTokkit 추정치로, 공급자별 토크나이저 또는 메시지 프레이밍과 차이가 날 수 있다.

정산은 Redis에서 상태 확정, 차액 반환 및 아웃박스 등록을 한 Lua 실행으로 처리한다. PostgreSQL은 UUID 기준으로 원장 삽입과 계정 차감을 단일 SQL 문에서 처리한다. DB 커밋 후 Redis 아웃박스 제거에 실패해도 재시도로 이중 차감되지 않는다. Redis의 요청과 잔액 키는 보존하며 PostgreSQL 잔액은 첫 홀딩 때 Redis 잔액 초기화에 사용한다.

홀딩 키는 600초 후 만료되고 정상 정산 시 삭제된다. 게이트웨이는 출력 청크를 응답 파이프라인에 넘긴 뒤 누적 출력 토큰과 적용 단가를 Redis 저널에 기록한다. JVM이 종료 신호 없이 중단되면 홀딩 만료 후 마지막으로 저장한 누적 출력 요금만 청구하고 차액을 반환한다. 청크를 넘긴 뒤 Redis에 기록하기 전 중단되면 마지막 청크의 요금은 복구에서 빠질 수 있다. 브라우저 수신을 과금 기준으로 삼으려면 별도의 클라이언트 ACK가 필요하다.

이전 PostgreSQL 볼륨은 `docker compose exec -T postgres psql -U gateway -d gateway`에 `infra/postgres/002-settlement-status.sql`의 내용을 입력해 `status` 열을 추가한다. 이전 빌드에서 만든 Redis 홀딩과 아웃박스는 이전 빌드로 먼저 정산을 완료한다.

```mermaid
flowchart LR
    Client[Chat API] --> Hold[Redis Lua 선홀딩]
    Hold --> Cache[pgvector 캐시 조회]
    Cache -->|적중| SSE[응답 전송]
    Cache -->|미적중| Main[메인 모델과 서킷 브레이커]
    Main -->|첫 출력 전 장애| Fallback[폴백 모델]
    Main --> SSE
    Fallback --> SSE
    SSE --> Settle[Redis Lua 정산 및 반환]
    Settle --> Ledger[비동기 PostgreSQL 원장]
```

기존 PostgreSQL 볼륨은 새 빌드를 시작하기 전에 Pre-flight 원장 마이그레이션을 적용한다.

```powershell
Get-Content -Raw infra/postgres/003-optimization-metadata.sql |
    docker compose exec -T postgres psql -v ON_ERROR_STOP=1 -U gateway -d gateway
```

## 멀티 프로바이더 원장 마이그레이션

기존 PostgreSQL 볼륨에서 Step A 빌드를 실행하기 전에 다음 마이그레이션을 적용한다. 새 볼륨은 초기 DDL에 포함되어 있다.

```powershell
Get-Content -Raw infra/postgres/004-model-credit-pricing.sql |
    docker compose exec -T postgres psql -v ON_ERROR_STOP=1 -U gateway -d gateway
```

`application.yml`의 6개 모델 단가는 로컬 테스트용 예시다. 공급자 어댑터와 WireMock 스텁은 Step B에 포함되며, 견적 선택 실행은 아래 예제를 사용한다.

## 7. 성능 검증 및 트러블슈팅 기록

### k6 부하 테스트 결과 (200 VUs, 55초)

아래 수치는 사용자가 제공한 측정 기록이다. 이번 변경에서 같은 부하 테스트를 다시 실행해 재현 여부를 확인하지는 않았다.

| 측정 항목 | 튜닝 전 | 튜닝 후 | 기록에 기재된 개선 항목 |
| --- | --- | --- | --- |
| Pre-flight 진단 응답 p95 | 142 ms | **18 ms (87% 단축)** | 임베딩 조회 전 규칙 기반 압축과 모호성 검사, 일부 경로 조기 종료 |
| 전체 게이트웨이 오버헤드 p95 | 310 ms | **46 ms (85% 단축)** | R2DBC 커넥션 풀 튜닝과 원장 적재 비동기 분리 |
| 동시성 초과 차감 방어 (50 경쟁 VUs) | 초과 차감 0건 | **초과 차감 0건, 49건 HTTP 402** | Redis Lua 원자적 선홀딩과 `noeviction` 정책 |

### Case 1. SSE 취소 시 중복 환불과 정산 누락

제공된 기록에서는 조기 연결 종료 중 취소와 오류 처리 경로가 겹치며 환불 중복이나 원장 누락을 관측했다. 구현은 `Flux.usingWhen`의 완료·오류·취소 경로를 공통 정산 메서드로 모으고, `AtomicBoolean`으로 요청당 정산 진입을 제어한다. Redis Lua와 PostgreSQL의 요청 UUID 제약이 재시도에서도 중복 반영을 방지한다. 제공된 기록에는 `StepVerifier.thenCancel()` 100회 반복 검증이 포함된다.

### Case 2. Redis 동기 AOF 환경의 쓰기 지연

제공된 기록에서는 `appendfsync always` 조건의 200 VUs 이상에서 선홀딩 p99가 상승했다. 잔액 차감, 홀딩 키 생성 및 TTL 지정은 하나의 Lua 호출로 실행해 네트워크 왕복을 줄인다. 제공된 기록의 p99 감소 폭은 60% 이상이다. fsync 횟수는 이 측정 기록에서 별도로 확인하지 않았다.

### PostgreSQL 원장 적재 장애 복구

1. R2DBC 원장 저장이 실패하면 200ms부터 지수 백오프로 최대 세 번 재시도한다.
2. 재시도를 모두 소진하면 Redis Lua가 정산 페이로드를 `settlement:dlq`에 `XADD`하고 같은 실행에서 기존 아웃박스 항목을 제거한다. Redis 격리에 실패하면 기존 아웃박스에서 다시 시도한다.
3. 복구 워커는 10초 간격으로 신규 이벤트와 소비자가 처리하지 못한 이벤트를 읽는다. PostgreSQL 커밋 이후 `XACK`하고 스트림 항목을 정리한다. DB가 계속 실패하면 이벤트는 pending 상태로 남는다. 멱등 원장 삽입과 계정 차감은 단일 SQL로 처리한다.

## 멀티 프로바이더 SSE 스텁 검증

OpenAI, Anthropic, Gemini 어댑터는 각각 아래 WireMock 경로를 기본으로 사용한다. 프롬프트에 `provider-429`, `provider-5xx`, `provider-slow`를 넣으면 429, 503 또는 2초 뒤 정상 스트림이 반환된다.

| 프로바이더 | 로컬 경로 | 주요 사용량 이벤트 |
| --- | --- | --- |
| OpenAI | `/openai/v1/chat/completions` | `stream_options.include_usage`로 마지막 사용량 청크 요청 |
| Anthropic | `/anthropic/v1/messages` | `message_start`와 누적 `message_delta` 사용량 병합 |
| Gemini | `/gemini/v1beta/models/{model}:streamGenerateContent?alt=sse` | `usageMetadata`의 입력, 캐시 입력 및 출력 사용량 |

어댑터의 사용량 이벤트는 누적값이다. Anthropic 캐시 쓰기 토큰은 입력 소계에, Gemini 사고 토큰은 출력 소계에 포함한다. 로컬 단가표에는 Anthropic 캐시 쓰기 전용 단가가 없다. 첫 출력 후 연결이 끊기면 공급자의 마지막 사용량 이벤트가 도착하지 않을 수 있다. 선택한 견적 옵션은 실행 파이프라인에서 해당 어댑터로 연결된다.

공급자 프로토콜 문서 [OpenAI SSE](https://developers.openai.com/api/reference/resources/chat/subresources/completions/streaming-events/) · [Anthropic SSE](https://platform.claude.com/docs/en/build-with-claude/streaming) · [Gemini Generate Content](https://aistudio.google.com/api-reference/generate-content)

```powershell
docker compose up -d --wait wiremock
'{"model":"gpt-4o","messages":[{"role":"user","content":"hello"}],"stream":true,"stream_options":{"include_usage":true},"max_completion_tokens":32}' |
    curl.exe -fsSN -H "Content-Type: application/json" --data-binary "@-" http://127.0.0.1:8089/openai/v1/chat/completions
'{"model":"claude-3-7-sonnet","messages":[{"role":"user","content":"hello"}],"stream":true,"max_tokens":32}' |
    curl.exe -fsSN -H "Content-Type: application/json" -H "anthropic-version: 2023-06-01" --data-binary "@-" http://127.0.0.1:8089/anthropic/v1/messages
'{"contents":[{"role":"user","parts":[{"text":"hello"}]}],"generationConfig":{"maxOutputTokens":32}}' |
    curl.exe -fsSN -H "Content-Type: application/json" --data-binary "@-" "http://127.0.0.1:8089/gemini/v1beta/models/gemini-2.5-pro:streamGenerateContent?alt=sse"
```

## 모델 견적 선택 및 실행

`POST /v1/chat/analyze`에 카탈로그의 `model`을 보내면 `complexity`, `recommendedOptionId`, `recommendations`, `costComparison`이 추가된다. 예를 들어 `{"prompt":"안녕하세요! 회의 내용을 요약해줘.","max_tokens":800,"model":"claude-3-7-sonnet"}`에서 낮은 복잡도와 비용 기준을 충족하면 `OPT_1_MODEL_AND_PROMPT`로 Haiku를 제안한다. `costComparison`은 원본과 옵션별 입력·출력 예상 비용을 USD와 크레딧으로 표시하며 절감 크레딧, 절감률, 절감 근거를 포함한다. `plan.estimatedCredits`는 허용된 폴백까지 고려한 홀딩 상한이다.

실행 요청은 원본 모델, 원본 사용자 메시지 하나와 원래의 `max_tokens`를 보내고, 응답에서 받은 `quoteId`와 `selectedOptionId`를 추가한다.

```json
{
  "model": "claude-3-7-sonnet",
  "messages": [{"role": "user", "content": "안녕하세요! 회의 내용을 요약해줘."}],
  "max_tokens": 800,
  "stream": true,
  "quoteId": "견적 응답의 UUID",
  "selectedOptionId": "OPT_1_MODEL_AND_PROMPT"
}
```

`X-User-Id`는 견적의 사용자와 일치해야 하며, 실행 요청에는 UUID `Idempotency-Key`가 필요하다. 견적 조회는 사용자 단위이고 실행 권한은 Redis 선홀딩과 같은 Lua 호출에서 확보된다. 잔액 부족이면 견적은 TTL 내 재시도할 수 있고, 승인된 실행의 정산 및 만료 복구는 견적을 삭제한다. 기존 `acceptOptimization=true`는 프롬프트만 최적화하는 `OPT_2`, `false`는 `OPT_3`에 해당한다. 모델을 생략한 분석 요청의 기존 견적 형식도 사용할 수 있다.

완료 시 공급자의 누적 사용량이 있으면 원장 정산에 사용한다. 취소·실패 시에는 SSE 응답 파이프라인에 전달한 출력만 로컬 토크나이저로 추정해 청구한다. 공급자 사용량 없이 정상 종료하면 로컬 입력·출력 추정치를 사용한다. 견적은 입력에 메시지당 32토큰의 프레이밍 여유를 두며, 공급자 사용량이 홀딩액을 넘으면 정상 완료로 처리하지 않는다. pgvector 응답 캐시가 적중하면 캐시 과금 경로를 사용한다. `saved_credits`는 실제 환불액과 별개인 원본 대비 견적 차액이다.

## Phase 4 부하 테스트 재현

이 시나리오는 외부 키가 없는 기본 WireMock 환경에서 실행한다. Docker Compose로 PostgreSQL, Redis, WireMock을 실행하고, 별도 터미널에서 최신 애플리케이션을 시작한다. 기존 PostgreSQL 볼륨은 위 마이그레이션을 순서대로 적용한다. 실행 도구는 [공식 k6 설치 안내](https://grafana.com/docs/k6/latest/set-up/install-k6/)를 참고한다.

```powershell
docker compose up -d --wait
.\gradlew.bat test
.\gradlew.bat bootRun
```

두 번째 PowerShell 창에서 매 실행마다 새 계정을 준비한다. 로컬 기본 PostgreSQL 계정은 `gateway`다.

```powershell
$env:RACE_USER_ID = [guid]::NewGuid().ToString()
$env:NO_CACHE_USER_ID = [guid]::NewGuid().ToString()
$env:WARM_CACHE_USER_ID = [guid]::NewGuid().ToString()
@"
INSERT INTO user_credits (user_id, balance_credits) VALUES
    ('$env:RACE_USER_ID', 2403),
    ('$env:NO_CACHE_USER_ID', 50000000),
    ('$env:WARM_CACHE_USER_ID', 50000000);
"@ | docker compose exec -T postgres psql -v ON_ERROR_STOP=1 -U gateway -d gateway

k6 run load-tests/concurrency.js
k6 run load-tests/cache.js
```

- `concurrency.js`는 기본 20 VU가 같은 계정에 각 한 번 요청한다. `hello` 입력 1토큰과 출력 상한 800토큰을 기본 단가 3으로 계산하면 선홀딩은 2,403 크레딧이다. 승인 1건, HTTP 402 응답 19건, 잔액 비음수를 모두 확인한다. 기존 통합 테스트의 1,000 크레딧에서 800 크레딧을 홀딩하는 조건은 Redis 계층에서 별도로 검증한다.
- `cache.js`는 캐시를 끈 계정과 캐시를 미리 채운 계정을 동시에 비교한다. 기본 부하는 변형별 100 VU씩 총 200 VU이며 55초 동안 실행한다. 준비·관리 요청을 제외한 p95와 WireMock 실제 호출 건수를 출력한다. 워밍 요청은 WireMock을 한 번 호출해야 하고, 이어지는 캐시 비교 구간에서는 추가 호출이 없어야 한다. WireMock 요청 기록을 활성화한 상태에서 실행한다.
- 환경 변수 `GATEWAY_URL`과 `WIREMOCK_URL`의 기본값은 각각 `http://127.0.0.1:8080`과 `http://127.0.0.1:8089`다. 짧은 점검은 `CACHE_VUS_PER_VARIANT=1`, `CACHE_DURATION=1s`로 실행하고, 동시 요청 수는 `RACE_VUS`로 조절한다.

SSE 연결 취소 시 차액 반환과 장애 후 원장 재적재는 Testcontainers·StepVerifier에서 검증한다. k6 비교 결과를 기록할 때는 실제 게이트웨이 측정과 스크립트용 HTTP 모의 서버 검증을 구분한다.

### 실제 WSL Docker 측정 (2026-12-09)

Ubuntu WSL2에서 Linux Docker Engine 29.10.1, Java 25, k6 2.4.0으로 실행했다. PostgreSQL·Redis·WireMock은 기본 Compose 이미지와 Redis 동기 AOF 설정을 유지했다. 포트 충돌을 피하기 위해 측정 인스턴스의 호스트 포트만 변경했다. 캐시 비교는 총 200 VU(구간별 100 VU), 55초의 1회 측정이며 워밍업과 관리 요청을 제외했다.

| 구간 | 요청 | WireMock 호출 | p95 |
| --- | ---: | ---: | ---: |
| 캐시 미사용 | 20,617 | 20,617 | 253.55 ms |
| 캐시 워밍 후 | 20,739 | 0 | 246.15 ms |

- 두 측정 구간의 HTTP 실패율은 0%였고, 캐시 구간의 관측 적중률은 100%였다. p95는 7.40ms(약 2.9%) 줄었다.
- 별도 선홀딩 경쟁에서 요청 20건 중 1건 승인, 19건 HTTP 402, 비음수 잔액 검사를 통과했다.
- Redis와 PostgreSQL을 포함한 Gradle 테스트 38건이 모두 통과했다. DLQ 재할당 및 아웃박스 96건 배치 회귀 테스트를 포함한다.
- 첫 200 VU 실행은 HTTP 타임아웃으로 실패했다. 짧은 진단 실행에서는 Redis가 직접 명령에 응답하고 PostgreSQL 연결이 유휴 상태인 동안 공유 Redis 소켓의 수신 큐에 데이터가 남아 있었다. 제한된 Redis 응답을 모두 읽고 다음 명령을 보내도록 배치 처리를 변경한 뒤 55초 재실행이 통과했다.
- 재실행 직후 아웃박스 대기 건수는 40,137건, DLQ는 0건이었다. 이 측정은 HTTP 응답과 Redis 정산까지의 지연을 보여준다. 대기 중인 PostgreSQL 원장 적재의 완료 시간은 측정하지 않았다.

### 아웃박스 배치 적재 후 재측정

릴레이는 최대 64개의 이벤트를 한 PostgreSQL 문장으로 적재한다. 이 문장에서 새로 들어간 원장 행만 계정별로 합산해 차감하며, 성공한 배치는 Redis에서 일괄 확인한다. 배치 실패 시 개별 재시도로 전환하고 반복 실패한 이벤트만 DLQ에 보관한다.

같은 WSL·Docker 환경에서 200 VU, 55초로 다시 측정했다. 두 실행의 요청 수는 각각 41,356건과 41,389건이며, 표는 단일 실행씩의 관측 결과다.

| 측정 항목 | 이전 실행 | 배치 적재 후 |
| --- | ---: | ---: |
| 부하 종료 직후 아웃박스 대기 | 40,137건 | 8,622건 |
| 부하 종료 후 아웃박스·DLQ가 모두 0건으로 확인될 때까지 | 미측정 | 7.798초 |
| 캐시 미사용 p95 | 253.55 ms | 308.21 ms |
| 캐시 사용 p95 | 246.15 ms | 300.70 ms |

재측정의 HTTP 실패는 0건이었다. 캐시 사용 구간의 요청 20,768건에서 WireMock 호출은 0건이었다. 선홀딩 경쟁 승인 1건과 캐시 워밍업 1건을 포함한 원장 41,391행을 확인했고, 검증 계정 세 개에서 원장 합계와 PostgreSQL·Redis 잔액이 일치했다. 테스트 39건을 모두 통과했다.

### 원장 배출 시간 재현

앞 절과 같이 새 계정 세 개를 만든 뒤 같은 ID를 Bash 환경 변수로 설정한다. 다른 트래픽이 없는 검증용 Compose 인스턴스에서 실행한다. 검증 스크립트는 Redis 아웃박스·DLQ 길이를 250ms 간격으로 확인하고, 큐가 비면 각 계정의 원장 건수와 양쪽 잔액을 대조한다.

```bash
set -o pipefail
mkdir -p build/phase4
k6 run --quiet load-tests/concurrency.js &&
  k6 run --quiet load-tests/cache.js 2>&1 | tee build/phase4/cache-summary.log &&
  DRAIN_STARTED_MS="$(date +%s%3N)" bash load-tests/verify-drain.sh build/phase4/cache-summary.log
```

### Redis 아웃박스 일괄 조회 후 재측정

릴레이는 준비된 요청 ID와 최대 64개 정산 저널을 하나의 Lua 호출에서 읽는다. 이전에는 ID 조회 한 번과 저널별 조회가 필요했다. 일괄 조회 중 해석할 수 없는 저널은 재처리를 위해 미루고, 같은 배치의 유효한 정산은 계속 진행한다.

같은 WSL·Docker 환경에서 200 VU, 55초로 재측정했다. 각 수치는 동일한 조건에서 실행한 한 회의 관측값이다.

| 측정 항목 | PostgreSQL 배치 적재 | Redis 일괄 조회 적용 |
| --- | ---: | ---: |
| 측정 요청 수 | 41,389건 | 42,152건 |
| 캐시 미사용 p95 | 308.21 ms | 211.72 ms |
| 캐시 사용 p95 | 300.70 ms | 202.04 ms |
| 부하 종료 후 아웃박스·DLQ가 모두 비어 있음을 관측한 시각 | 7.798초 | 0.525초 |

재측정에서 HTTP 실패는 0건이었다. 캐시 사용 구간의 21,157건은 WireMock을 추가로 호출하지 않았다. 종료 후 첫 조회에서 아웃박스와 DLQ가 이미 0건이었으므로 0.525초는 배출 완료 시점의 관측 상한이다. 선홀딩 경쟁 승인 및 캐시 워밍업을 포함한 원장 42,154행과 세 계정의 Redis·PostgreSQL 잔액이 일치했다. Docker를 사용한 Gradle 테스트 40건이 통과했다.


## 호출 프로젝트·사용자 인증

기존 로컬 예제는 인증을 끈 기본 구성에서 실행한다. 외부에서 접근하는 서버에는 `GATEWAY_AUTHENTICATION_ENABLED=true`를 지정하고 HTTPS로만 요청을 받는다.

인증 토큰 하나는 프로젝트 하나와 게이트웨이 사용자 UUID 하나에 연결된다. 호출 프로젝트의 백엔드가 자체 사용자 인증 후 해당 사용자의 토큰을 사용한다. 같은 UUID를 서로 다른 프로젝트에 등록하면 기동이 실패한다. 별도 프로젝트용 지갑이 필요하면 새 UUID를 발급한다.

1. 암호학적으로 안전한 난수 32바이트를 패딩 없는 Base64URL로 인코딩하여 43자 토큰을 생성한다. 서버에는 토큰 문자열의 소문자 16진수 SHA-256 해시만 등록한다.
2. 환경 변수 `GATEWAY_AUTHENTICATION_CREDENTIALS_0_PROJECTID`, `GATEWAY_AUTHENTICATION_CREDENTIALS_0_USERID`, `GATEWAY_AUTHENTICATION_CREDENTIALS_0_TOKENSHA256`에 각각 프로젝트 식별자, 사용자 UUID, 해시를 지정한다. 추가 사용자는 인덱스를 1부터 이어서 사용한다.
3. 진단·완성 요청에 `Authorization: Bearer <token>`과 등록한 `X-User-Id`를 넣는다. 잔액 조회에는 같은 Bearer 토큰과 URL의 사용자 UUID를 사용한다. 토큰이 없거나 유효하지 않으면 `401`, 사용자 UUID가 자격 증명과 일치하지 않으면 `403`을 반환한다. `/actuator/health`는 상태 확인에 사용할 수 있다.

토큰을 교체할 때는 같은 프로젝트·사용자에 새 해시를 추가해 재기동한 뒤 호출 프로젝트를 새 토큰으로 바꾼다. 이전 해시를 제거하고 재기동하면 이전 토큰의 접근이 종료된다.


## 선택 사항 · 공급자 실 API 연결

기본값에서는 모든 네이티브 어댑터가 WireMock을 사용한다. 표의 환경 변수를 공급자별로 설정하고 애플리케이션을 재시작하면 해당 어댑터만 공식 HTTPS API를 사용한다. 키는 환경 변수나 비밀 저장소에서 주입한다.

| 공급자 | 활성화 환경 변수 | 키 환경 변수 |
| --- | --- | --- |
| OpenAI | `GATEWAY_OPENAI_LIVE=true` | `GATEWAY_OPENAI_API_KEY` |
| Anthropic | `GATEWAY_ANTHROPIC_LIVE=true` | `GATEWAY_ANTHROPIC_API_KEY` |
| Gemini | `GATEWAY_GEMINI_LIVE=true` | `GATEWAY_GEMINI_API_KEY` |

Anthropic에는 워크스페이스에 연결된 키를 사용한다. 공급자가 지원하는 모델 ID와 계약 단가를 배포용 `gateway.model-pricing`에 별도로 등록하고 해당 모델로 `/v1/chat/completions`를 호출한다. 기본 카탈로그는 테스트 단가이며, Claude 3.7 Sonnet과 Claude 3.5 Haiku 항목은 로컬 스텁용이다. [Claude 모델 지원 중단 안내](https://platform.claude.com/docs/ko/about-claude/model-deprecations)

처음 연결을 확인할 때는 `"cache": false`를 지정한다. 공유 서버에는 호출 프로젝트 인증도 활성화한다. 실 API 요청에는 공급자 요금이 발생할 수 있다.

## License

This project is licensed under the [MIT License](LICENSE).
