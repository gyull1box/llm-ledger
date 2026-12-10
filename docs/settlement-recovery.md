# 정산 원장 장애 대응

## 감지

| 지표 | 확인 명령 | 판단 기준 |
|---|---|---|
| PostgreSQL 연결 | 게이트웨이 `/actuator/health`의 R2DBC 상태 또는 PostgreSQL `pg_isready` | 연결 불가가 지속되면 원장 적재가 지연된다. |
| 아웃박스 대기 | `ZCARD billing:outbox`, `ZRANGE billing:outbox 0 0 WITHSCORES` | 대기량이 여러 릴레이 주기 동안 늘면 적재 지연을 조사한다. 선두 점수는 다음 처리 가능 시각의 Unix 밀리초이며, 재시도로 바뀔 수 있다. |
| 격리 및 재처리 | `XLEN settlement:dlq`, `XPENDING settlement:dlq settlement-recovery` | 새 격리 항목이 생기거나 복구 후 여러 재처리 주기 동안 보류가 줄지 않으면 해당 요청 ID와 오류 로그를 대조한다. |

### Actuator 지표

Actuator의 `metrics` 엔드포인트는 내부 모니터링 경로에만 노출한다. 예를 들어 로컬 검증에서는 `MANAGEMENT_ENDPOINTS_WEB_EXPOSURE_INCLUDE=health,metrics`로 설정하고 `/actuator/metrics/settlement.dlq.pending`을 조회한다.

| 지표 | 의미 |
|---|---|
| `settlement.outbox.pending` | 아웃박스 항목 수 |
| `settlement.outbox.ready.delay` | 첫 아웃박스 항목이 처리 가능해진 뒤 지난 초 |
| `settlement.dlq.pending` | DLQ 스트림 항목 수 |
| `settlement.dlq.oldest.age` | 가장 오래된 DLQ 항목의 경과 초 |
| `settlement.metrics.sample.age` | 마지막 Redis 관측 이후 경과 초 |

기본 관측 주기는 5초다. 첫 관측 전에는 지표 값이 `-1`이며, Redis 오류가 나면 마지막 값을 유지한다. 적체 경보와 함께 샘플 신선도를 확인한다. 예를 들어 `sample.age`가 15초를 넘으면 큐가 비어 보이더라도 Redis 연결과 수집 상태를 먼저 점검한다.

### 경보 기준

| 조건 | 기본 기준 | 설정 키 |
|---|---|---|
| `DEAD_LETTERS` | DLQ 1건 이상 | `gateway.settlement.alert.dlq-count` |
| `OUTBOX_DELAY` | 첫 처리 가능 항목의 지연 30초 이상 | `gateway.settlement.alert.outbox-delay` |
| `STALE_SAMPLE` | 마지막 Redis 관측 또는 기동 이후 15초 이상 관측 실패 | `gateway.settlement.alert.stale-after` |

조건이 활성화되면 경고 로그를 남기고, 해소되면 정보 로그를 한 번 남긴다. Redis 관측이 실패하는 동안에는 기존 큐 경보를 유지하고, 유효한 샘플에서 해소를 확인한다. `/actuator/metrics/settlement.alert.active?tag=condition:DEAD_LETTERS`는 해당 조건의 활성 상태를 1 또는 0으로 반환한다. 알림 채널은 로그 또는 이 지표를 수집하는 모니터링 시스템에서 연결한다.

`settlement.alert.transitions`는 조건별 경보 발생과 해소 횟수를 누적한다. 예를 들어 `/actuator/metrics/settlement.alert.transitions?tag=condition:DEAD_LETTERS&tag=transition:opened`에서 DLQ 경보가 발생한 횟수를 조회한다. `transition:resolved`는 해소 횟수다. 프로세스가 재시작되면 카운터는 0부터 다시 시작하므로, 장기간 집계에는 모니터링 시스템에 수집한 카운터의 증가량을 사용한다.


## 복구

1. PostgreSQL 네트워크, 접속 자격 증명, 읽기·쓰기 가능 여부와 디스크 상태를 확인하고 원인을 복구한다.
2. 릴레이와 복구 워커가 실행 중인지 확인한다. 정상 상태에서 릴레이는 1초, 복구 워커는 10초 간격으로 실행된다. 실패한 정산은 Redis 아웃박스 또는 DLQ에 남고 복구 워커가 다시 적재한다. 재처리에는 기존 요청 UUID를 사용한다.
3. 실패한 요청 ID로 확정 행과 계정 잔액을 대조한다. 요청별 조회가 `RECORDED`이고 원장 행이 한 건이며, 해당 작업들이 아웃박스와 DLQ에서 빠졌는지 확인한다. 다른 트래픽이 없다면 Redis와 PostgreSQL 잔액도 일치해야 한다.
4. 특정 정산이 반복해서 남으면 요청 ID, 워커 오류, 원장 제약 조건을 확인한다. 원인 해결 후 기존 워커의 재처리를 확인한다. 수동 `XACK`이나 Redis 키 삭제는 아직 원장에 들어가지 않은 정산을 잃을 수 있다.

## 격리 환경 재현

Java 25와 Docker를 사용하는 검증 전용 Compose 프로젝트에서 실행한다. `--verify-outage`는 해당 프로젝트의 PostgreSQL을 중지·재기동하고, Redis를 일시 정지·재개해 지표 수집 경보를 확인한다.

```bash
docker compose up -d --wait postgres redis wiremock
./gradlew bootJar
python3 load-tests/ack-process-smoke.py --verify-outage
```

예를 들어 최종 ACK 후 PostgreSQL에 연결할 수 없을 때 Redis가 차감을 확정하고 원장 쓰기 이벤트를 DLQ로 이관한다. PostgreSQL이 돌아오면 같은 요청 ID가 원장에 한 번 기록되고, 재시도 큐가 비며 Redis와 PostgreSQL 잔액이 일치한다.
