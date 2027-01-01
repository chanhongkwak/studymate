# PostgreSQL에서 지갑 데드락과 지점 잠금 대기 구분하기

예약과 환불은 여러 회원의 지갑을 변경한다. [예약 서비스](../../src/main/java/com/studymate/reservation/application/service/ReservationService.java)는 회원 UUID 순으로 처리하고, 신규 예약은 지점 행을 잠근 뒤 방 행을 잠근다. 이 두 규칙이 동시 요청에 어떤 영향을 주는지 확인했다.

지갑 두 개를 반대로 잠그면 한 거래가 롤백됐고, 동일한 순서로 잠그면 대기 후 두 거래가 모두 커밋됐다. 한 지점의 서로 다른 방을 예약할 때도 두 번째 요청은 지점 행에서 기다렸다.

## 실험 조건과 결과

[LockOrderPostgresIntegrationTest.java](../../src/test/java/com/studymate/reservation/LockOrderPostgresIntegrationTest.java)에서 Java 21, Spring Boot, PostgreSQL 16.16의 기본 격리 수준인 READ COMMITTED를 사용했다. 두 작업 스레드는 각각 TransactionTemplate으로 독립 트랜잭션을 열었다. 커밋과 롤백이 끝난 뒤 별도 트랜잭션으로 저장된 값을 다시 읽었다.

| 조건 | 대기 관계 | DB에서 확인한 결과 |
| --- | --- | --- |
| 지갑을 반대 순서로 잠금 | A가 B를, B가 A를 기다림 | 커밋 1건, 롤백 1건. 잔액 101, 101 |
| 회원 UUID 순으로 잠금 | B가 A의 커밋을 기다림 | 커밋 2건. 잔액 102, 102 |
| 같은 지점의 서로 다른 방 예약 | B가 A의 지점 잠금 해제를 기다림 | 예약 2건. 각 예약 총액 100, 네 명의 잔액 각각 50 |

최초 로컬 실험에서 세 조건을 각각 3회 실행해 모두 예상 결과를 확인했다. 아래 로그는 첫 실행에서 발췌했다. 프로세스 번호와 중단될 거래는 실행마다 달라질 수 있다.

## 1. 반대 순서로 지갑을 잠그면 왜 잔액이 101일까?

`oppositeOrderAbortsOneTransaction`은 실제 WalletRepository를 호출한다. 두 지갑의 시작 잔액은 각각 100이다. 거래 하나가 끝까지 실행되면 두 지갑에 각각 1이 더해진다. 이 증액은 롤백 여부를 구분하기 위한 테스트용 연산이다.

1. 거래 A는 지갑 1을, B는 지갑 2를 잠근다. 각자 1을 더하고 `flush()`로 변경 SQL을 실행하되 커밋은 보류한다.
2. 두 거래가 모두 첫 잠금을 확보하도록 `CyclicBarrier`에서 기다린다. 이후 각자 상대방이 잠근 지갑을 요청한다.
3. PostgreSQL이 순환 대기를 감지해 한 거래를 중단한다. 예외의 원인에서 SQLSTATE `40P01`을 확인한다. 다른 예외가 발생하면 테스트는 실패한다.

~~~text
ERROR:  deadlock detected
DETAIL:  Process 12728 waits for ShareLock on transaction 750; blocked by process 17724.
         Process 17724 waits for ShareLock on transaction 749; blocked by process 12728.
LAB reverse: [COMMIT, 40P01] balances=101,101
~~~

먼저 실행된 UPDATE도 커밋 전에는 롤백된다. 두 지갑 모두 성공한 거래의 증액만 남았다.

## 2. 회원 UUID 순으로 잠그면 대기는 남아도 두 거래가 끝난다

`memberIdOrderWaitsThenBothCommit`은 회원 UUID로 정렬한 동일한 목록을 두 거래에 전달한다. A가 두 지갑을 잠근 채 커밋을 보류하고 B가 첫 지갑을 요청한다. 이때 B는 첫 잠금조차 얻지 못하므로 1번처럼 첫 잠금 뒤에 두 작업을 모으면 테스트 자체가 멈출 수 있다.

대신 `observeWait`에서 별도 연결로 다음 조건을 확인한 뒤 A가 커밋하도록 한다. 단순히 일정 시간이 지났다는 이유로 잠금 대기가 발생했다고 판단하지 않는다.

~~~sql
SELECT query
FROM pg_stat_activity
WHERE pid = ? AND wait_event_type = 'Lock'
  AND ? = ANY(pg_blocking_pids(pid));
~~~

첫 번째 인자는 B의 세션 PID, 두 번째는 A의 세션 PID다. 대기 중인 SQL의 대상이 `wallet`인지도 검사한다. A가 커밋하면 B도 같은 순서로 두 지갑을 처리한다.

~~~text
LAB ordered: commits=2 balances=102,102
~~~

두 실험은 예약 서비스의 잠금 순서를 저장소 수준에서 재현했다. 실제 예약 서비스에서 정렬을 제거하거나 모든 경로에서 데드락이 발생하지 않음을 증명한 실험은 아니다.

## 3. 방이 다른데도 지점에서 기다리는 이유

`differentRoomsStillWaitOnSameBranch`는 실제 `ReservationService.create`를 호출한다. 같은 지점에 두 방을 만들고 스터디, 그룹장, 참석자, 지갑을 모두 분리했다. 각 스터디는 두 명이 같은 날 10시부터 12시까지 서로 다른 방을 예약한다.

첫 호출이 반환된 뒤에도 바깥 트랜잭션을 열어 두고 두 번째 요청을 보냈다. 2번과 같은 방식으로 두 번째 세션이 첫 번째 세션에 막혔고, 대기 SQL이 다음 구문을 포함하는 것을 확인했다.

~~~sql
from branches b1_0 where b1_0.id=$1 for no key update of b1_0
~~~

첫 거래가 커밋된 뒤 두 번째 예약도 성공했다. 두 예약 ID가 서로 다르고 각 예약의 방과 총액이 맞는지, 네 명의 잔액이 모두 100에서 50으로 줄었는지 검사했다.

~~~text
LAB branch: rooms=2 reservations=2 balances=50,50,50,50
~~~

지점의 운영 상태를 확인할 때 같은 행을 먼저 잠그므로 방이 달라도 대기한다. 잠금 범위를 줄이기 전에는 지점 비활성화와 예약이 동시에 발생할 때의 허용 조건을 정의해야 한다. 커밋 시점을 의도적으로 제어했으므로 이 실험으로 실제 지연 시간이나 처리량을 추정할 수는 없다.

## 회귀 테스트 결과

세 테스트를 추가한 뒤 로컬에서 Gradle 9.5.1로 전체 회귀 테스트를 실행했다. JUnit XML 기준 **272건 통과**(PostgreSQL 통합 테스트 204건 포함), 실패·오류·건너뜀은 모두 0건이었다. 앞서 반복한 실험 9회는 이 집계에 합산하지 않았다.

이 실행에서는 Docker 엔진에 접근할 수 없어 임시 PostgreSQL 16.16 프로세스에 테스트 DB 9개를 구성했다. Docker 호출만 대체하고 실제 Gradle 테스트와 XML 판정 로직을 실행했다. GitHub Actions의 컨테이너 생성과 정리는 PR 실행 로그에서 별도로 확인할 수 있다.

## 실행 및 CI 확인

Java 21, Docker, PowerShell을 준비하고 저장소 루트에서 필요한 명령 하나를 실행한다. 테스트는 `create-drop`을 사용한다. 스크립트가 준비한 임시 DB만 사용하고 개발·운영 DB로 연결 주소를 변경하지 않는다.

~~~powershell
# 잠금 실험 세 건만 실행
./scripts/test-mvp.ps1 -Suite LockLab

# GitHub Actions와 같은 전체 회귀 테스트
./scripts/test-mvp.ps1 -IncludeRegression
~~~

[테스트 스크립트](../../scripts/test-mvp.ps1)는 임시 PostgreSQL 16 컨테이너에 `studymate_lock_lab`을 만들고 호스트의 `127.0.0.1:55448`에 연결한다. 포트가 이미 사용 중이면 먼저 사용 중인 프로세스를 확인한다. 별도 GitHub Secret은 필요 없다. 종료 시 해당 실행에서 만든 컨테이너를 정리하고 기존 환경 변수를 복원한다.

[GitHub Actions](../../.github/workflows/ci.yml)는 main 대상 PR과 main 푸시에서 전체 회귀 테스트를 실행한다. 일반 Gradle 실행에서는 환경 변수 조건 때문에 이 클래스가 건너뛰어질 수 있다. 스크립트는 실행 후 아래 XML에서 세 메서드의 이름과 실패·오류·건너뜀 건수를 확인한다. 파일이나 필수 테스트가 없거나 한 건이라도 건너뛰면 실패한다.

~~~text
build/test-results/test/TEST-com.studymate.reservation.LockOrderPostgresIntegrationTest.xml
~~~

첫 번째 실험의 `deadlock detected` 로그는 의도적으로 재현한 결과다. 통과 여부는 예외 코드와 최종 잔액을 검사한 JUnit 결과로 판단한다. CI 실패 시 `test-reports` 아티팩트에서 XML과 HTML을 확인한다.
