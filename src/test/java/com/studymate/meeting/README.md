# #42 모임 API 동시성·인증·시간 경계 추가 검증

## 기존 테스트와의 비교

#96의 `MvpFlowPostgresIntegrationTest`에는 실제 JWT의 만료·변조 거부와
사용자 전체 흐름이 있다. 예약·QR 테스트에도 동시성, 출결·예약 시간 경계,
예약 조회의 참여 상태 검증이 있다. 그러나 아래의 **모임 API** 조합은
검증 대상과 경쟁 자원이 달라 기존 테스트만으로 완료 처리할 수 없었다.

| #42 체크리스트 | 이번 검증 메서드 | 확인하는 결과 |
|---|---|---|
| 모임 생성과 수정의 같은 시간대 동시 요청 | simultaneousCreateAndUpdateCannotPersistOverlap | 5회 반복, 생성/수정 선행 순서 교대, 1건 성공·1건 409, 저장 일정 중복 0 |
| 서로 다른 모임의 같은 시간대 수정 반복 | simultaneousUpdatesCannotPersistOverlap | 5회 반복, 선행 모임 교대, 패자의 전체 행 불변, 저장 일정 중복 0 |
| 요청 종료 후 실제 저장 일정 중복 확인 | assertNoOverlap (모든 경쟁 시나리오) | 독립 JDBC 쿼리로 같은 스터디의 취소되지 않은 모임 교차 구간 0 확인 |
| 스터디 종료와 모임 생성·수정 경쟁 | endingStudySerializesWithMeetingWrites | 생성/수정 × 종료 선행/후행 4건, 종료 후 쓰기 409 또는 먼저 성공한 제안 자동 취소, 활동 회원 COMPLETE |
| 그룹장 위임과 모임 수정·취소 경쟁 | transferSerializesWithOldLeaderMutation | 수정/취소 × 위임 선행/후행 4건, 이전 그룹장 후행 요청 403·행 불변, 먼저 성공한 변경 보존, 새 그룹장 생성 허용 |
| 만료 JWT 요청 401 | expiredJwtCannotAccessMeetingEndpoints | 기존 #96의 공통 인증 검증에 더해 모임 생성·상세·목록·수정·취소 5경로 모두 401·DB 불변 |
| SUSPENDED 계정의 모임 작업 차단 | suspendedAccountCannotCreateReadUpdateOrCancelMeetings | 활성 상태에서 발급한 JWT라도 정지 후 5경로 모두 403·DB 불변 |
| REJECTED 참여자의 상세·목록 차단 | rejectedMembershipCannotReadDetailOrList | 두 조회 403, 정상 참여자 상세 조회 200 |
| 현재 시각 = 생성할 모임 시작 시각 | creationAtExactlyStartIsRejectedWithoutRows | 400·모임 미생성 |
| 현재 시각 = 기존 시작 시각의 수정·취소 | updateAndCancelAtExactlyExistingStartAreRejectedWithoutChanges | 두 요청 409·전체 행 불변 |
| COMPLETE 회원의 종료 시각 조회 경계 | completedMemberReadBoundaryUsesInclusiveEndTime | 종료 1마이크로초 전/정확히 일치/1마이크로초 후: 상세 403/200/200, 목록 0/1/1 |
| 수정 성공 updatedAt·updatedBy | successfulUpdateAndCancelPreserveCreationAuditAndPersistActorAndTime | 위임받은 그룹장 ID와 고정한 수정 시각이 DB에 저장됨 |
| 취소 성공 CANCELED·updatedAt·updatedBy | 같은 메서드 | CANCELED와 취소 시각·처리자 DB 검증 |
| 수정·취소 후 createdAt·createdBy 보존 | 같은 메서드 | 최초 생성 시각·기존 그룹장 ID 유지 |
| 일정 중복 수정 실패의 데이터·감사 정보 롤백 | overlapFailureRollsBackFieldsAuditAndResponsesAfterAutoFlush | 제목·설명·비용·시간 변경 후 중복 조회에서 409, 전체 모임 행·RSVP·대상 명단 원상 유지 |

현재 정책은 생성 시 응답 기간과 예약 마감까지 최소 48시간을 확보해야 한다.
과거 #42에 적힌 시작 시각 일치 검증도 유지하되, 이것만으로 최신 생성 시간
정책 전체를 검증했다고 보지는 않는다. 투표·예약 마감 검증은 기존 회귀 테스트를 재사용한다.
스터디 종료 시 시작 전 제안 자동 취소는 이미 구현되어 이번 경쟁 테스트에 포함했다.

## 실행

Java 21, Docker Desktop Linux 엔진이 필요하다. 저장소 루트에서 실행한다.

```powershell
# #42 전용: 28개 (반복·매개변수 실행 포함)
.\scripts\test-mvp.ps1 -Suite Meeting -JavaHome 'C:\Users\User\.jdks\ms-21.0.10'

# #42 + #96 및 기존 회귀 테스트
.\scripts\test-mvp.ps1 -Suite Meeting -IncludeRegression -JavaHome 'C:\Users\User\.jdks\ms-21.0.10'
```

기존 실행 스크립트를 확장했다. 기본 `-Suite Mvp` 동작은 유지하며,
`-IncludeRegression`은 이제 두 이슈의 테스트를 모두 포함한다.
`MEETING_PG_TEST=true`가 아니면 새 테스트는 건너뛴다.

전용 URL은 `127.0.0.1:15442/meeting_api_test`이다. 스크립트가 매 실행마다
고유 이름·라벨의 PostgreSQL 16 컨테이너를 만들고 tmpfs에 데이터를 저장한다.
기존 개발 DB의 5435 포트·Compose 서비스·영구 볼륨은 사용하지 않는다.
컨테이너는 성공·실패 시 ID로 제거하고 환경변수는 원래대로 복구한다.
강제 프로세스 종료로 finally가 실행되지 않았다면 출력된 컨테이너 이름만 확인해 정리한다.

회귀 실행 시 별도 DB를 위해 55436, 55437, 15438, 55439, 15440, 15441도
사용한다. 모든 포트는 루프백에만 바인딩한다. 충돌 시 기존 서비스를 종료하지
않고 실행을 중단한다. 기본 `contextLoads`처럼 개발 DB 설정을 상속할 수 있는
테스트는 패키지 필터로 제외한다. 테스트 URL·계정은 DynamicPropertySource로
고정하고 각 테스트 시작 시 실제 URL·DB 이름을 확인한다.

## 동시성 검증 방식과 한계

- 요청은 MockMvc → 실제 JWT 필터 → Controller → Service → PostgreSQL을 거친다.
  정상 JWT는 로그인 API에서 발급하며 만료 토큰만 테스트용 키로 서명한 fixture다.
- 회원·참여 상태·시설은 이슈 전용 fixture다. 각 실행은 독립 UUID를 사용한다.
  SUSPENDED 전환은 해당 테스트 계정에만 적용한다.
- 단일 요청 테스트는 실제 서비스 트랜잭션으로 커밋한다.
- 경쟁 테스트는 첫 API 요청을 외부 테스트 트랜잭션에서 실행하고 flush한 뒤
  커밋을 잠시 보류한다. 두 번째 API 요청이 `pg_stat_activity.wait_event_type = 'Lock'`
  상태에 도달한 것을 확인한 후 첫 트랜잭션을 커밋한다.
- 두 요청 완료 후 별도 JDBC 조회로 저장 결과와 롤백을 확인한다. 타임아웃이
  나거나 잠금 대기가 관찰되지 않으면 통과로 처리하지 않는다.
- 생성/수정 및 수정/수정은 각각 5회 반복하고 선행 요청을 교대한다.
  종료·위임은 각각 양쪽 선행 순서와 두 작업 종류를 매개변수로 검증한다.
  임의 스케줄링·부하 테스트나 모든 교착 조합을 포괄하는 검증은 아니다.
- 도메인 시각은 요청 스레드별 `LocalDateTime.now(Asia/Seoul)`을 고정한다.
  실제 JWT 시계는 바꾸지 않는다. DB 시간 경계는 PostgreSQL 정밀도에 맞춰
  마이크로초 단위로 검증한다. 자동 마감 스케줄러는 비활성화한다.
- 실제 네트워크 서버·프런트엔드·운영 배포·개발 데이터는 범위 밖이다.

결과: `build/reports/tests/test/index.html`,
`build/test-results/test/TEST-com.studymate.meeting.MeetingApiPostgresIntegrationTest.xml`.

## 실행 결과 — 2026-12-08 (Asia/Seoul)

Java 21.0.10 / Gradle 9.5.1 / 임시 PostgreSQL 16에서 실행했다.

| 실행 | 테스트 수 | 실패 | 오류 | 건너뜀 |
|---|---:|---:|---:|---:|
| #42 단독 (`-Suite Meeting`) | 28 | 0 | 0 | 0 |
| #42 + 기존 회귀 (`-Suite Meeting -IncludeRegression`) | 206 | 0 | 0 | 0 |

두 실행 모두 새 컨테이너에서 소스·테스트 재컴파일부터 수행했다.
전체 회귀는 기존 #96·예약·출결·지갑·인증·예외 응답 178개와 신규 28개를 포함한다.
잠금 대기 관찰을 포함한 경쟁 검증은 18개 실행이다(반복 10개, 순서 조합 8개).
테스트 후 컨테이너가 제거됐고 `studymate.test=issue42` 컨테이너가 남지 않았음을 확인했다.
운영 Java 소스·application 설정·개발 DB는 변경하지 않았으며 커밋·푸시는 하지 않았다.
