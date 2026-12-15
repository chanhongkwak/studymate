# 예약 재시도의 중복 차감과 스터디 간 중복 예약 방지

스터디장이 예약을 요청한 뒤 응답을 받지 못해 같은 요청을 다시 보낼 수 있다. 첫 요청이 이미 성공했다면 기존 예약과 분담 금액을 돌려줘야 한다. 두 요청이 동시에 도착해도 **모임당 예약은 한 건, 비용을 부담하는 지갑별 차감은 한 건**이어야 한다.

## 트랜잭션 안에서 먼저 조회하면 충분할까?

예약 저장과 참석자별 MC 차감을 하나의 트랜잭션으로 묶으면 마지막 참석자의 잔액이 부족할 때 앞선 차감도 함께 롤백할 수 있다. 하지만 요청마다 별도 트랜잭션이 시작되므로 두 요청이 같은 조회 결과를 보고 판단할 수 있다.

다음은 잠금 없이 기존 예약을 조회한다고 가정한 시나리오다.

| 순서 | 요청 A | 요청 B |
| --- | --- | --- |
| 1 | 기존 예약 없음 확인 | |
| 2 | | 기존 예약 없음 확인 |
| 3 | 예약 생성 시도 | 예약 생성 시도 |

현재 DB의 `UNIQUE (meeting_id)`는 중복 저장을 막는다. 하지만 이 제약에만 의존하면 한 요청은 제약 위반으로 실패할 수 있다. 같은 요청을 재시도한 사용자에게 첫 예약 결과를 돌려주려면 두 번째 요청이 기존 예약을 확인할 수 있어야 한다.

## 예약과 지갑에서 중복을 판단하는 기준

### 1. 예약을 조회하기 전에 스터디를 잠근다

[ReservationService.create](../../src/main/java/com/studymate/reservation/application/service/ReservationService.java)는 모임의 스터디 ID를 먼저 조회한 뒤 [JpaStudyRepository](../../src/main/java/com/studymate/study/infrastructure/JpaStudyRepository.java)의 `PESSIMISTIC_WRITE` 잠금을 획득한다.

최초 요청 시점에는 잠글 예약 행이 없다. 반면 스터디 행은 이미 존재하므로 두 요청이 같은 행에서 대기하도록 만들 수 있다. 요청 A가 커밋하면 대기하던 B가 잠금을 얻고, 모임과 요청자의 권한을 확인한 뒤 모임 ID로 기존 예약을 조회한다.

| 조회 결과 | 처리 |
| --- | --- |
| 기존 예약 없음 | 예약 조건을 검증하고 예약, 참석자별 차감 및 분담 내역을 저장한다. |
| 같은 방에 확정된 예약이 있음 | 기존 예약과 참석자별 분담 내역을 반환한다. 차감 로직은 실행하지 않는다. |
| 다른 방에 예약되어 있거나 이미 취소된 예약이 있음 | 충돌로 처리한다. |

스터디 단위로 잠그기 때문에 같은 스터디의 다른 모임 예약도 서로 기다릴 수 있다. 서로 다른 스터디가 같은 방을 예약하는 경우에는 이 잠금만으로 보호할 수 없다.

### 2. 지갑 거래는 예약 ID와 지갑 ID로 구분한다

[WalletTransactionService.create](../../src/main/java/com/studymate/wallet/application/service/WalletTransactionService.java)는 지갑을 잠근 뒤 다음 형식의 멱등성 키로 처리 이력을 확인한다.

```text
거래유형:참조ID:지갑ID
RESERVATION_DEBIT:<예약 ID>:<지갑 ID>
```

같은 예약에 세 명이 참여하면 지갑 ID가 달라 세 건의 차감이 가능하다. 같은 지갑에 같은 키로 다시 요청하면 금액이 같을 때 기존 거래를 반환하고, 금액이 다르면 충돌로 처리한다. [초기 스키마](../../db/init/001_initial_schema.sql)에서도 `idempotency_key`에 유니크 제약을 둔다.

**지갑의 멱등성 키만으로는 중복 예약을 막을 수 없다.** 같은 모임에 서로 다른 예약 ID가 발급되면 지갑 거래 키도 달라진다. 그래서 예약 단계에서는 모임 ID를, 차감 단계에서는 예약과 지갑의 조합을 확인한다.

### 3. 취소할 때는 최초 분담액을 기준으로 반환한다

총 303 MC를 두 명이 나누면 기본 부담액은 151 MC이고 1 MC가 남는다. 예약 시 참석자 순서를 섞고 앞에서부터 나머지만큼 한 명당 1 MC를 더 배분한다. 같은 요청에서 다시 추첨하면 총액은 맞더라도 개인별 부담액이 바뀔 수 있다.

따라서 재요청과 취소 모두 저장된 `reservation_participant.amount`를 읽는다. 차감과 반환은 거래 유형이 달라 각각의 키를 갖는다. [MVP 통합 테스트](../../src/test/java/com/studymate/mvp/MvpFlowPostgresIntegrationTest.java)의 `cancellationRefundsExactStoredSharesOnlyOnce`는 취소를 두 번 요청해도 각 지갑에 최초 분담액만 한 번씩 반환되는지 확인한다.

## 서로 다른 스터디가 같은 방을 요청하면 어떻게 될까?

스터디 A와 B가 동시에 101호를 요청하면 모임 ID와 스터디 행이 서로 다르다. 두 요청 모두 각자의 첫 예약이므로 기존 예약을 반환할 수 없다. 시간이 겹치면 한 요청만 성공해야 한다.

`ReservationService.create`는 스터디를 잠근 뒤 [지점](../../src/main/java/com/studymate/reservation/infrastructure/branch/BranchJpaRepository.java)과 [방](../../src/main/java/com/studymate/reservation/infrastructure/room/RoomJpaRepository.java)을 순서대로 잠근다. 두 요청은 이미 같은 지점 행에서 경쟁한다. 먼저 처리된 예약이 커밋되면 뒤따른 요청은 방을 잠근 뒤 [시간대 중복 조회](../../src/main/java/com/studymate/reservation/infrastructure/reservation/ReservationJpaRepository.java)를 수행한다.

같은 방의 확정 예약 중 아래 두 조건을 모두 만족하는 건이 있으면 새 예약을 거절한다.

```text
기존 시작 < 새 종료 AND 기존 종료 > 새 시작
```

예를 들어 19:00~20:00 예약이 있으면 19:30~20:30 요청은 거절한다. 20:00~21:00 요청은 기존 종료와 새 시작이 같아 두 번째 조건이 거짓이므로 허용한다.

현재 지점 단위 잠금은 같은 지점의 서로 다른 방을 예약할 때도 대기를 발생시킬 수 있다. 동시 요청 테스트는 전체 처리 경로의 결과를 검증하며, 방 잠금만의 효과를 따로 측정하지는 않는다.

## 검증 결과

[PostgreSQL 통합 테스트](../../src/test/java/com/studymate/reservation/ReservationPostgresIntegrationTest.java)에서 다음 동작을 검증했다.

| 테스트 | 확인 내용 |
| --- | --- |
| `successfulRetryReturnsSameAllocationAndDoesNotDebitAgain` | 순차 재요청의 예약 ID와 참석자별 분담 내역이 일치한다. |
| `concurrentSameMeetingIsChargedOnce` | 동시 요청 두 건이 같은 예약 ID를 반환한다. 예약 1건, 참석자 3명, 차감 3건만 저장되고 각 잔액은 분담액만큼만 감소한다. |
| `differentRoomOnRetryConflicts` | 같은 모임에 다른 방을 요청하면 기존 예약과 차감 내역을 유지하고 충돌을 반환한다. |
| `lastPayerInsufficientRollsBackEarlierDebits` | 마지막 참석자의 잔액이 부족하면 먼저 처리한 차감도 롤백된다. |
| `concurrentDifferentStudiesCannotDoubleBookRoom` | 같은 방과 시간에 두 스터디가 동시에 요청하면 한 건은 성공하고 한 건은 충돌한다. 예약과 차감은 성공한 쪽만 저장된다. |
| `overlapRejected`, `adjacentReservationAllowed` | 일부 시간이 겹치면 거절하고, 기존 예약이 끝나는 시각에 시작하면 두 예약을 모두 저장한다. |

2026년 12월 14일 Render 배포 환경에서는 같은 모임과 방으로 예약 요청을 **순차 재전송**했다. 재요청에도 HTTP 201이 반환됐지만 예약 ID가 같았고 예약은 1건으로 유지됐다. 세 계정 모두 최초 차감 후 잔액인 9,900 MC를 유지했고 각 지갑의 예약 차감 내역은 한 건이었다. 동시 요청은 위 PostgreSQL 통합 테스트에서 검증했다.
