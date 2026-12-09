# llm-ledger 시스템 명세

## 목적 및 적용 범위

llm-ledger는 LLM 기능을 사용하는 프로젝트에서 사용자 입력이 모델에 전달되기 전 연결하는 공통 게이트웨이다. 애플리케이션은 진단 API로 필수 입력과 출력 한도, 반복·모호한 표현, 유사 이력을 확인하고 구조화 제안과 견적을 표시할 수 있다. 실행 API는 선택한 요청 및 모델을 중계하고 사용량, 크레딧과 원장 기록을 관리한다. 고객 상담, 문서 검색·요약, 번역, 개발 자동화는 같은 인터페이스를 사용할 수 있다.

## 로컬 계약

Compose 프로젝트 이름은 `llm-gateway`다. PostgreSQL 16은 `pgvector/pgvector:0.8.1-pg16`을 사용하며 기본 데이터베이스와 사용자는 `gateway`다. 초기화 DDL은 `infra/postgres/001-init.sql`에서 로드한다. PostgreSQL, Redis 7.4, WireMock 3.13.1은 각각 루프백 5432, 6379, 8089에 노출한다. Redis는 AOF, 동기 fsync 및 noeviction을 사용한다. Ollama 0.11.10은 선택 프로필에서 11434로 실행한다.

## 도메인 규칙

UUID Idempotency-Key 하나당 Lua에서 예상 최대 비용을 홀딩한다. 잔액이 부족하면 402를 반환한다. 홀이 600초 후 만료되며, 정상 완료·취소·실패 시 한 번만 차액을 반환하고 홀딩 키를 삭제한다. 정상 완료는 프롬프트와 완료 토큰을 포함한다. 취소 및 실패는 SSE 응답 파이프라인으로 넘긴 청크를 기준으로 과금하며, 유효 청크가 없는 실패는 0이다. PostgreSQL 원장은 UUID로 멱등 처리한다.

메인 모델에는 Resilience4j 서킷 브레이커와 타임아웃을 적용한다. 첫 출력 전에 429, 5xx, 타임아웃 또는 서킷 오픈이 발생하면 폴백 단가를 사용한다. 캐시 허용 요청은 만료와 사용자 범위를 확인하고 코사인 유사도 0.92 이상이면 모델 생성 호출을 생략하고 CACHE_HIT로 기록한다.

## API

- `POST /v1/chat/completions`는 `X-User-Id`와 `Idempotency-Key`, JSON `model`, `messages`, `max_tokens`, `stream`을 받는다. 스트리밍은 SSE, 비스트리밍은 JSON으로 응답한다.
- `GET /v1/credits/{userId}`는 Redis 가용 잔액과 PostgreSQL 누적 정산을 반환한다.

## 검증

1. 1,000 크레딧 계정에서 800 크레딧 홀딩을 20건 동시에 요청하면 한 건만 승인된다.
2. 2,000 크레딧을 홀딩하고 500토큰을 전송한 뒤 StepVerifier로 취소하면 단가 1의 테스트에서 1,500 크레딧을 즉시 반환한다.
3. WireMock이 요청의 절반에 오류 또는 지연을 발생시키면 폴백 단가로 정산한다.
4. 유사도 0.92 이상인 후속 요청은 모델 생성 호출 없이 CACHE_HIT로 정산한다.

## Pre-flight 프롬프트 진단과 승인

### Step A · 원장 데이터 계약

`settlement_ledger`의 `optimization_status`는 `SKIPPED`, `ACCEPTED`, `REJECTED` 중 하나다. `original_estimated_tokens`와 `saved_tokens`는 원본 총 토큰 상한과 견적상 절감량을 기록한다. 총 토큰 상한은 프롬프트 토큰 추정치와 출력 상한의 합이다. 절감량은 승인된 견적의 원본 상한에서 최적화 상한을 뺀 비음수 값이다. 거절은 절감량 0, 견적 없는 기존 요청은 `SKIPPED/0/0`으로 저장한다. 견적 절감량은 실제 청구 토큰 및 환불 크레딧과 별도다. 원장 INSERT와 계정 차감은 기존 단일 SQL 문에서 유지한다.

신규 볼륨은 `infra/postgres/001-init.sql`을 사용한다. 기존 볼륨에는 `003-optimization-metadata.sql`을 적용한 뒤 Step A 애플리케이션을 실행한다.

### Step B · 진단 및 견적 API

`POST /v1/chat/analyze`는 `X-User-Id`와 원본 `prompt`, `max_tokens`를 받는다. 진단에 모델 생성 API를 호출하거나 크레딧을 홀딩하지 않는다. 순수 Java 규칙, 로컬 토크나이저 및 PostgreSQL pgvector 검색을 사용한다.

1. 사용자와 임베딩 모델이 같은 최근 이력 또는 캐시에서 코사인 유사도 0.90 이상을 찾으면 `SIMILAR_HISTORY_WARNING`과 캐시 ID를 반환한다. 프리플라이트 진단 임계값 0.90과 실행 캐시 적중 임계값 0.92는 각각 적용한다.
2. 인사말과 완곡 표현을 정리하며 `BOILERPLATE_REMOVED`를, 반복 문장이 확인되면 `REDUNDANCY_DETECTED`를 반환한다.
3. 짧고 광범위한 요청에는 `BROAD_REQUEST`를, 모호한 분량이나 누락된 제약에는 `MISSING_CONSTRAINTS`를 반환한다. 구체적인 제약 예시를 제안에 표시한다.
4. 문장을 목적 및 대상, 핵심 제약사항, 출력 형식 순서의 마크다운 슬롯으로 정리한다. 순서와 구조가 바뀌면 `CONTEXT_REORDERED`를 반환한다. 사용자 요구와 원문에 근거한 사실을 보존한다.

응답은 `quoteId`, 원본 프롬프트, `structuredOptimizedPrompt`, 품질 점수 `before`와 `after`, 피드백 목록, 원본 및 최적화 추정 토큰, 절감 추정 토큰, `optimizedMaxTokens`를 포함한다. 명시적인 출력 제약이 적용되고 모호성이 해소된 경우에만 출력 상한을 낮춘다. 견적은 사용자와 원본에 바인딩해 `quote:{quoteId}`에 TTL 300초로 저장한다.

### Step C · 견적 승인 및 원장 반영

- `quoteId`를 생략하면 기존 경로로 실행하고 `SKIPPED`를 기록한다. `acceptOptimization=true`에 필요한 견적 ID가 빠지면 400을 반환한다.
- 견적을 승인하면 저장된 구조화 프롬프트와 `optimizedMaxTokens`로 홀딩 및 실행하고 `ACCEPTED`와 견적 절감량을 기록한다.
- 유효한 견적을 거절하면 견적의 원본 프롬프트와 원본 `max_tokens`로 홀딩 및 실행하고 `REJECTED`와 절감량 0을 기록한다.
- 견적이 만료되거나 조회되지 않으면 410을, 같은 사용자의 원본과 일치하지 않으면 409를 반환하고 홀딩하지 않는다. 다른 사용자의 견적은 조회되지 않은 것으로 처리한다.
- 승인 결정과 견적 추정치는 홀딩 시 Redis 저널에 보존하여 완료·실패·취소·복구 경로에서 같은 원장 값을 기록한다. 홀딩이 성립한 실행의 종료 시 견적을 삭제한다. 크레딧 부족으로 시작하지 못한 실행은 견적 TTL 내 재시도할 수 있다. 기존 요청 UUID 멱등성 규칙을 유지한다.

단계별로 Gradle Wrapper 테스트를 실행한다. 최종 검증은 장문 군더더기 압축 및 입력 토큰 절감, 모호한 체크리스트 요청의 피드백·슬롯 정렬·출력 상한 하향, 승인 및 거절 시 실제 홀딩과 원장 기록을 포함한다.

## 멀티 프로바이더 단가 및 모델 추천

### Step A · 단가 카탈로그와 정산 원장

`gateway.model-pricing`의 버전과 모델별 입력·출력·캐시 입력 단가를 `ModelPricingRegistry`에서 바인딩한다. 로컬 기본 카탈로그는 OpenAI의 `gpt-4o`와 `gpt-4o-mini`, Anthropic의 `claude-3-7-sonnet`과 `claude-3-5-haiku`, Gemini의 `gemini-2.5-pro`와 `gemini-2.5-flash`다. 단가표는 WireMock 기반 로컬 검증용 예시이며 공급자의 실제 청구 가격과 별개다.

통합 단위는 달러 10억분의 1에 해당하는 정수 크레딧 단위다. 단가는 토큰 1개당 해당 단위로 구성한다. 기본 홀딩 견적은 비할인 입력 토큰 상한 × 입력 단가 + 출력 토큰 상한 × 출력 단가다. 실행 후보에 폴백이 있으면 승인 가능한 후보의 견적 중 최댓값을 확보한다. 확정 비용은 비캐시 입력, 공급자가 확인한 캐시 입력, 출력에 각각 단가를 곱해 더한다. 공급자 캐시 입력 할인과 게이트웨이 pgvector 응답 캐시 과금은 별도 정책이다. 금액 계산은 정수 오버플로와 Redis Lua의 정확 범위(0~2^53−1)를 검증한다.

원장의 `provider`는 실행 공급자이며 `requested_model`과 `executed_model`은 요청과 실제 실행을 구분한다. `input_unit_price`, `output_unit_price`, `cached_input_unit_price`는 실행 단가 스냅샷이다. `held_credits`와 `settled_credits`는 기존 정산 금액 컬럼에서 생성한다. `saved_credits`는 원본 옵션 견적과 선택 옵션 견적의 비음수 차액이며 실제 환불은 기존 `released_credits`에 기록한다. Step A의 기존 행과 호출은 단가 스냅샷 없이 기존 수치를 사용하며 `saved_credits`는 0이다. 기존 볼륨에는 `004-model-credit-pricing.sql`을 적용한다.

### Step B · 프로바이더 어댑터

`LlmProviderAdapter`는 OpenAI, Anthropic, Gemini별 요청·SSE 청크·토큰 사용량을 변환한다. 기본 환경은 WireMock의 `/openai/...`, `/anthropic/...`, `/gemini/...` 경로를 사용한다. 타임아웃, 첫 청크 전 폴백, 취소 정산의 기존 동작을 유지한다.

### Step C · 추천과 선택 실행

로컬 규칙 분류기는 프롬프트 길이, 코드와 수식, 아키텍처 표현 및 요약·번역·변환 신호를 사용해 `LOW`, `MEDIUM`, `HIGH`를 판정한다. 견적은 다음 세 옵션의 대상 모델, 프롬프트, 출력 상한, 금액 견적 및 선택 가능 여부를 300초 동안 보존한다.

- `OPT_1_MODEL_AND_PROMPT`는 LOW 요청의 플래그십 모델에 대해 같은 프로바이더의 경량 모델과 구조화 프롬프트를 제안한다. 조건을 만족하지 않으면 선택 불가로 반환한다.
- `OPT_2_PROMPT_ONLY`는 모델을 유지하면서 구조화 프롬프트를 적용한다. HIGH 요청에서는 이 옵션을 우선 권장한다.
- `OPT_3_ORIGINAL`은 원본 모델, 프롬프트 및 출력 상한을 유지한다.

`POST /v1/chat/completions`는 `quoteId`와 `selectedOptionId`를 검증한 뒤 저장된 옵션으로 홀딩하고 실행한다. 견적이 유효한 동안 단가 버전과 금액을 고정하고, 실행 단가 스냅샷을 정산 저널에 보존한다. 기존 견적 승인 요청의 호환성과 Idempotency-Key, 402 응답 및 견적 정리 규칙을 유지한다. 통합 테스트는 Anthropic 경량 모델 선택과 절감액, 고복잡도 플래그십 유지와 SSE 취소 환불, 세 프로바이더의 통합 지갑 차감을 검증한다.


## 호출 프로젝트·사용자 인증

- `gateway.authentication.enabled=true`에서는 진단, 모델 실행, 레거시 SSE 및 잔액 조회에 프로젝트·사용자별 Bearer 토큰을 요구한다. 로컬 개발 기본값은 기존 헤더 기반 호출을 허용한다.
- 자격 증명은 프로젝트 식별자, 게이트웨이 사용자 UUID, 고엔트로피 토큰의 SHA-256 해시로 구성한다. 인증 활성화 시 자격 증명이 비어 있거나 토큰 해시가 중복되거나 하나의 사용자 UUID가 서로 다른 프로젝트에 연결되어 있으면 서버 기동을 중단한다.
- 인증한 UUID와 채팅 요청의 `X-User-Id` 또는 잔액 조회 경로의 UUID가 일치해야 한다. 유효한 토큰이 없으면 `401`, UUID 불일치는 `403`으로 응답한다. 이 검사는 견적·캐시·홀딩보다 먼저 실행된다.


## 공급자 실 API 인증

- 네이티브 어댑터의 실 API 모드는 공급자별로 명시적으로 활성화한다. 활성화한 공급자는 키 누락 시 기동을 중단하고, 해당 키를 고정된 공급자 공식 HTTPS 호스트의 인증 헤더에만 사용한다. WireMock 모드의 네이티브 어댑터에는 키를 보내지 않는다.
- 모델 ID와 정산 단가는 배포용 `gateway.model-pricing` 카탈로그에 등록한다. 로컬 예시 카탈로그와 정산 규칙은 유지한다.
