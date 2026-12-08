# #96 MVP 핵심 사용자 흐름 통합 검증

`MvpFlowPostgresIntegrationTest`는 실제 Spring MVC/Security 필터, 서비스,
JPA와 PostgreSQL을 사용한다. MockMvc로 Controller에 요청하며 별도 HTTP 서버나
프런트엔드를 실행하지 않는다. 인증 객체를 직접 주입하지 않고 매 테스트에서
회원가입·로그인 API가 발급한 JWT를 Authorization 헤더에 전달한다.

## 실행

Java 21과 Docker Desktop의 Linux 엔진이 필요하다. 저장소 루트에서 실행한다.

```powershell
# 현재 JAVA_HOME이 Java 21이면 -JavaHome은 생략 가능
.\scripts\test-mvp.ps1 -JavaHome 'C:\Users\User\.jdks\ms-21.0.10'

# 기존 예약·QR·출결·지갑·인증·공통 예외 테스트도 함께 실행
.\scripts\test-mvp.ps1 -JavaHome 'C:\Users\User\.jdks\ms-21.0.10' -IncludeRegression
```

#42 작업에서 실행 스크립트에 `-Suite Meeting`을 추가했다. 기본값은 `Mvp`이며,
현재 `-IncludeRegression`은 #42 모임 API 테스트도 포함한다.
추가 전용 DB는 `127.0.0.1:15442/meeting_api_test`이다.
아래 178개 결과는 #96 완료 시점의 기록이며 #42 추가 후 결과는
`../meeting/README.md`를 참고한다.

스크립트는 고유 이름의 `postgres:16` 컨테이너를 만들고 데이터 디렉터리를
tmpfs에 둔다. 기존 Compose 컨테이너·개발 DB·영구 볼륨은 사용하지 않는다.
사용한 컨테이너는 성공·실패 시 `finally`에서 ID로 제거하고 환경변수는 복구한다.
프로세스를 강제 종료해 finally가 실행되지 않으면 출력된 `studymate-issue96-*`
컨테이너만 확인 후 정리한다. Docker Desktop 자체는 종료하지 않는다.

| 용도 | 루프백 포트 | 전용 DB |
|---|---|---|
| #96 | 15441 | mvp_flow_test |
| 지갑 회귀 | 55436 | wallet_test |
| 예약 생성 회귀 | 55437 | reservation_test |
| 예약 조회·출결 회귀 | 15438 | reservation_read_test |
| 예약 취소 회귀 | 55439 | reservation_cancel_test |
| QR 회귀 | 15440 | reservation_qr_test |

기존 테스트 URL을 재사용하므로 포트는 고정이다. 사용 중인 포트가 있으면
실행을 중단하며 기존 서비스를 종료하거나 개발 DB URL로 대체하지 않는다.
컨테이너 인증은 테스트 전용 trust이며 포트는 127.0.0.1에만 공개한다.

새 테스트는 `MVP_PG_TEST=true`일 때만 활성화된다. `DynamicPropertySource`로
전용 URL·계정·JWT 설정을 고정하고, 각 테스트 시작 시 실제 접속 URL·DB 이름을
확인한다. 스키마는 `create-drop`이며 테스트끼리 고유 사용자·시설·스터디를
사용한다. 요청 전체를 감싸는 테스트 트랜잭션은 없고 실제 서비스 커밋 결과를
별도 JDBC 조회로 검증한다. 자동 마감 스케줄러는 새 테스트에서 비활성화한다.

**필터 없는 `gradlew test`는 실행하지 않는다.** 기존
`StudymateApplicationTests.contextLoads`가 개발 datasource를 상속하기 때문이다.
재실행 스크립트는 해당 클래스를 선택하지 않는다. `-IncludeRegression`에는
H2 메모리 DB를 쓰는 지갑 테스트도 포함된다.

## 시나리오와 확인 근거

| 테스트 메서드 | 검증 범위 |
|---|---|
| signupLoginApprovalVoteReservationAndQrAttendance | 회원·지갑 생성, 로그인 JWT 인증, 스터디 생성·신청·승인, 참석/불참 및 과반 마감, 예약·저장된 분담액·차감 거래·재시도, QR 개설만으로 출석되지 않음, 담당자 직접 입퇴실, 일반 참석자 스캔·개인 권한·재사용 거부, 3회차 출결과 DB 시각 일치 |
| cancellationRefundsExactStoredSharesOnlyOnce | 별도 예약의 취소, 원래 분담액별 환불·잔액·거래·모임 상태, 중복 취소의 멱등성, 취소 후 QR 차단 |
| insufficientLastPayerRollsBackEarlierDebitAndReservation | UUID 처리 순서상 마지막 부담자 잔액 부족, 선행 차감·거래·예약·참석자·QR 관리 데이터 롤백, 잔액 보충 후 재시도 |
| missingTamperedAndExpiredJwtAreRejectedByRealFilter | 무인증·서명 변조·유효 서명이지만 만료된 JWT의 401, 유효 로그인 JWT의 성공, 잘못된 비밀번호 거부 |
| permissionsAndCrossStudyIdsDoNotMutateState | 비그룹장 승인·예약·취소 차단, 승인 대기자의 투표·조회 차단, 다른 스터디 ID로 예약 접근 차단, 불참자 QR 접근 차단, 개인 권한의 소유자·용도·담당자 검사, 실패 후 정상 권한 사용 가능 |
| reservationRequiresClosedPollAndMajority | 미마감·과반 미달 예약 거부 및 잔액·예약 미변경 |
| expiredPersonalGrantAndCheckInDeadlineLeaveNoAttendance | 개인 토큰 만료 시각과 입실 마감 시각의 거부, 출결 미생성·권한 미소비 |

MC 분배는 303 MC를 두 명에게 나눠 나머지 배분까지 검증한다.
회원가입·로그인·승인·투표·예약·출결·취소는 모두 API로 실행한다.
이슈에서 허용한 운영자 역할·지점·방·초기 MC만 fixture로 준비하며,
잔액 부족 시나리오도 해당 테스트 회원의 잔액만 조절한다. 실제 결제는 수행하지 않는다.

예약·출결의 도메인 시각은 기존 테스트와 같은 Mockito의 스레드 로컬
`LocalDateTime.now(Asia/Seoul)` 고정 방식으로 제어한다. JWT는 실제 시스템
시각으로 발급·검증한다. 만료 JWT만 테스트용 키로 과거 만료일을 지정해 만든
서명된 fixture이며, JWT 파서나 필터를 mock하지 않는다.

## 제외 범위

- #42의 모임 생성·수정·위임·종료 경쟁 및 전체 시간 경계 조합
- 실제 네트워크 서버, 프런트엔드 QR 이미지·카메라
- 실제 결제·활동 보상·상점·공결·출결 정정·경고·제재
- 운영 설정·실제 배포·기존 운영 데이터 마이그레이션

결과는 `build/reports/tests/test/index.html` 및 `build/test-results/test/TEST-*.xml`에
생성된다.

## 검증 결과 — 2026-12-08 (Asia/Seoul)

Java 21.0.10, Gradle 9.5.1, 임시 PostgreSQL 16에서 검증했다.
위 `-IncludeRegression` 명령을 실행해 소스·테스트를 재컴파일하고
**178개 테스트, 실패 0, 오류 0, 건너뜀 0**으로 통과했다.

| 클래스 | 테스트 수 |
|---|---:|
| MvpFlowPostgresIntegrationTest | 7 |
| ReservationPostgresIntegrationTest | 51 |
| ReservationReadPostgresIntegrationTest | 38 |
| ReservationCancelPostgresIntegrationTest | 32 |
| ReservationQrPostgresIntegrationTest | 9 |
| ReservationQrCodeServiceTest | 25 |
| WalletPostgresIntegrationTest | 12 |
| WalletTransactionServiceTest | 1 |
| JwtErrorResponseTest | 1 |
| ExceptionResponseTest | 2 |

스크립트의 임시 컨테이너 생성·DB 준비·테스트·자동 제거까지 실제 실행했다.
개발 DB(5435)에 접속하는 contextLoads는 제외했다. 운영 소스·설정 변경 없이
통과했으며, 이 결과는 위 시나리오의 검증이지 모든 입력·모든 동시 실행 순서나
#42의 완료를 의미하지 않는다.
