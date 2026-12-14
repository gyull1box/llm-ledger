# 개발 지침

- SPEC.md와 docker-compose.yml의 인프라 계약을 우선한다. Compose의 이미지, 포트 및 마운트 경로를 유지한다.
- Java 25, Spring Boot 4.2+, WebFlux 및 Netty를 사용한다. DTO와 이벤트는 불변 record로, 한정된 상태는 sealed interface와 패턴 매칭으로 모델링한다.
- WebFlux 파이프라인에서 block(), Thread.sleep(), JDBC를 사용하지 않는다. PostgreSQL에는 Spring Data R2DBC를 사용한다.
- Redis 크레딧 변경은 src/main/resources/scripts의 Lua에서 원자적으로 처리한다. `hold:{idempotencyKey}`에는 TTL을 설정하고 정산 시 삭제한다.
- 요청받은 Phase 단위로 진행한다. JUnit 5, Testcontainers, Reactor StepVerifier로 SPEC.md 검증 조건을 확인하고 Gradle Wrapper로 테스트한다.
- SSE 완료, 취소, 오류의 정산은 AtomicBoolean으로 가드한다.

## Pre-flight 변경 규칙

- Step A는 명세, 스키마와 원장 모델을 확장한다. Step B는 로컬 규칙 엔진, pgvector 중복 탐지와 견적 API를 구현한다. Step C는 승인 실행과 통합 테스트를 연결한다. 각 단계마다 Gradle Wrapper로 테스트한 뒤 다음 단계로 진행한다.
- 진단은 순수 Java 규칙과 로컬 토크나이저, pgvector를 사용한다. 견적 조회에는 사용자 범위와 TTL 300초를 적용하며 시작한 실행이 끝나면 견적 키를 삭제한다.
- `OptimizationDecision`은 sealed interface 및 record로, `FeedbackType`은 enum으로 표현한다. 견적 추정치와 실제 청구 크레딧은 별도로 유지한다.
- 기존 요청 기본값은 `SKIPPED/0/0`이다. 승인 정보는 Redis 정산 저널, 재시도와 복구, PostgreSQL 원장까지 일관되게 전달한다. Compose 인프라와 기존 과금·환불 규칙을 보존한다.

## 멀티 프로바이더 비용 정산 규칙

- 모델 단가의 출처는 버전이 지정된 `gateway.model-pricing` 카탈로그다. 로컬 검증은 WireMock과 예시 단가를 사용한다.
- 입력·출력·공급자 캐시 입력 단가는 토큰당 정수 크레딧 단위로 계산한다. 금액 계산에는 오버플로와 Redis Lua의 정확한 정수 범위를 검증한다.
- 실행 단가는 요청·실행 모델과 함께 스냅샷으로 기록한다. 견적 절감액, 실제 청구액, 반환액은 각각 보존한다.
- 단계 순서는 카탈로그·원장, 어댑터·스텁, 로컬 복잡도 추천·선택 실행이다. 각 단계 완료 후 Gradle Wrapper 테스트를 실행한다.

## Git 커밋 및 단계별 푸시

- 각 Step을 완료하면 Gradle Wrapper의 `test`를 실행한다. 실패한 상태에서는 커밋하지 않는다. 통과한 테스트와 환경 제약으로 건너뛴 테스트를 구분한다.
- 변경을 논리적 단위로 커밋한다. 제목은 Conventional Commits 형식 `<type>(<scope>): <한글 제목>`을 사용한다. 콜론 앞 type과 scope는 영문으로 적고, 콜론 뒤 제목은 자연스러운 한글로 적는다. scope는 선택이며 제목은 50자 이내이고 마침표로 끝나지 않는다. 예시는 `test(perf): 부하 테스트 시나리오 추가`다.
- type은 `docs`, `infra`, `test`, `feat`, `fix`, `perf`, `refactor` 중 작업에 맞게 고른다. 본문은 한글로 `Why:`, `What:`, `Verified:`를 작성한다. Why는 목적, What은 주요 변경 파일과 동작, Verified는 검증 결과를 담는다. What과 Verified는 글머리표로 구분한다.
- 여러 단계를 모호한 제목의 커밋으로 묶지 않는다. 각 단계 검증과 커밋 후 지정된 원격 저장소 `https://github.com/gyull1box/llm-ledger.git`에 푸시하고 원격 브랜치의 SHA를 확인한다. 원격이 진전된 경우 일반 푸시의 거부 결과를 확인한 뒤 양쪽 이력을 검토한다.


## PII 및 대사 변경 규칙

- PII 진단은 로컬 규칙으로 처리한다. 요청 매핑과 복원 본문을 로그나 캐시에 저장하지 않는다. 사용량 집계는 모델에 실제로 보낸 입력과 모델 출력 기준으로 유지한다.
- 만료된 홀딩의 부분 사용량 복구를 유지한다. 청구할 사용량 없이 전액 반환한 건만 `EXPIRED_RECLAIMED`로 기록한다.
- 대사의 기본 동작은 감사이며 보정에는 명시적 활성화와 관리자 권한을 요구한다. 홀딩·아웃박스·복구가 진행 중인 요청이 잔액 보정에 의해 사라지지 않도록 검증한다.


## 프롬프트 최적화 순서와 검증

- PII 플레이스홀더 치환, 보수적 인사말·감정어 제거, 의도 분류와 슬롯 조립 순서를 지킨다. 숫자·기한·기술 키워드·사용자의 제약과 치환된 플레이스홀더를 유지한다.
- 의도는 분석·디버깅, 비교·추천, 요약·정리, 초안·작성으로 구분한다. 규칙으로 해석할 수 없는 조건은 원문에 남긴다.
- PromptOptimizerGeneralizationTest에서 CS 환불 안내, WebFlux 중복 환불 분석, 퇴근 경로 비교의 조건 보존을 확인한다. 무료 시연 화면의 요청 검토는 Ollama 없이 검증한다.