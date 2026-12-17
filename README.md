# StudyMate

오프라인 스터디의 **가입 승인, 모임 참석 투표, 공간 예약, 비용 분담, QR 출결**을 하나의 흐름으로 관리하는 Spring Boot 백엔드입니다.

스터디에 가입한 사람과 실제 모임에 참석하는 사람은 다를 수 있습니다. StudyMate는 모임별로 투표 대상을 기록하고, 참석이 확정된 사람을 기준으로 방 정원과 비용을 계산합니다. 출결도 같은 예약의 참여자에게만 기록합니다.

[핵심 설계](#핵심-설계) · [인프라](#인프라) · [데이터 모델](#데이터-모델) · [로컬 실행](#로컬-실행) · [테스트](#테스트) · [문제 해결 기록](#문제-해결-기록)

## 한 모임이 예약되기까지

스터디원 3명 중 2명이 참석하고 시간당 101 MC인 방을 3시간 이용하는 [통합 테스트 사례](src/test/java/com/studymate/mvp/MvpFlowPostgresIntegrationTest.java)입니다. MC는 서비스 내부 포인트입니다.

1. **투표** — 스터디장은 모임을 만들면 자동으로 참석 처리됩니다. 나머지 두 명이 각각 참석과 불참으로 응답하면 전원 응답으로 투표가 마감됩니다. 참석자가 투표 대상의 과반수이므로 예약할 수 있습니다.
2. **예약** — 총액 303 MC를 두 명에게 151 MC와 152 MC로 나눕니다. 참석자 순서를 무작위로 섞어 나머지 1 MC를 배분하고, 각자의 부담액을 저장합니다. 불참자에게는 청구하지 않습니다.
3. **예약 이후** — 모임을 진행하면 QR 스캔으로 받은 개인 권한으로 입실·퇴실을 기록합니다. 예약을 취소하면 저장한 분담액을 그대로 돌려줍니다. 다시 추첨하면 1 MC를 더 냈던 사람이 덜 받을 수 있기 때문입니다.

**직접 검증하기** · JDK 21과 Docker 엔진이 준비되어 있다면 저장소 루트의 PowerShell에서 아래 명령을 실행합니다. [테스트 스크립트](scripts/test-mvp.ps1)가 임시 PostgreSQL을 띄우고, 테스트가 전용 계정·방·잔액을 준비합니다. 배포 계정이나 운영 비밀값은 필요하지 않습니다.

```powershell
./scripts/test-mvp.ps1 -Suite Mvp
```

이 테스트는 Spring Security 필터를 포함한 MockMvc 요청과 실제 PostgreSQL을 사용합니다. 모임 시각은 테스트에서 제어하므로 입실 가능 시간까지 기다릴 필요가 없습니다.

## 핵심 설계

### 예약 요청이 두 번 도착하면 어떻게 처리할까?

같은 방에 대한 요청이라도 **같은 모임의 재시도인지, 서로 다른 모임의 경쟁인지**에 따라 결과가 달라집니다.

| 상황 | 처리 방식 | 검증 결과 |
| --- | --- | --- |
| 같은 모임이 같은 방을 다시 요청 | 스터디 행을 잠근 뒤 기존 예약과 분담 내역을 조회 | 두 요청에 동일한 예약 ID 반환, 추가 차감 없음 |
| 서로 다른 스터디가 같은 방과 시간을 요청 | 지점과 방을 순서대로 잠근 뒤 확정 예약의 시간대 중복 검사 | 한 건만 성공, 다른 요청은 충돌 처리 |
| 마지막 참석자의 잔액이 부족 | 예약과 참석자별 차감을 하나의 트랜잭션으로 처리 | 앞서 처리한 차감까지 롤백 |

지갑 거래에는 `거래 유형:참조 ID:지갑 ID`로 구성한 멱등성 키를 사용합니다. 예약 ID가 달라지면 거래 키도 달라지므로, 예약 단계에서도 모임별 중복 생성을 막습니다.

현재 예약 처리는 스터디, 지점, 방 순서로 잠급니다. 같은 지점에서 서로 다른 방을 예약해도 지점 잠금을 기다릴 수 있습니다. [예약 처리 코드](src/main/java/com/studymate/reservation/application/service/ReservationService.java) · [동시성 테스트](src/test/java/com/studymate/reservation/ReservationPostgresIntegrationTest.java)

### 탈퇴한 회원이 스터디장으로 남지 않도록 하려면?

회원 탈퇴는 회원 정보를, 스터디장 위임은 스터디 정보를 변경합니다. 두 요청이 서로 다른 행을 수정해도 같은 회원의 상태에 의존합니다. 탈퇴와 위임에서 **위임 대상 회원의 행**을 공통으로 잠그고, 잠금을 얻은 뒤 탈퇴 여부와 관리 중인 스터디 유무를 확인합니다.

통합 테스트에서는 PostgreSQL의 `pg_stat_activity`로 잠금 대기를 확인하고, 탈퇴와 위임 중 어느 요청이 먼저 처리되더라도 탈퇴한 스터디장이 남지 않는지 검증했습니다.

### QR을 스캔하면 바로 출석 처리될까?

스캔은 개인별 입실 또는 퇴실 권한을 발급합니다. 실제 출결은 이 권한을 사용한 요청에서 기록합니다. [QR 통합 테스트](src/test/java/com/studymate/reservation/ReservationQrPostgresIntegrationTest.java)에서는 같은 권한을 동시에 사용해도 입실 기록이 하나만 남고, 기한이 지난 권한으로는 입실할 수 없는지 확인합니다.

## 인프라

![StudyMate의 GitHub Actions 빌드 및 테스트, Render 배포와 사용자 요청 흐름](docs/architecture/infrastructure.png)

| 영역 | 구성 |
| --- | --- |
| 애플리케이션 | Java 21, Spring Boot 4.1.0, Gradle Wrapper 9.5.1 |
| 인증·인가 | Spring Security, JWT |
| 데이터 저장 | Spring Data JPA, Hibernate, PostgreSQL 16 |
| 검증 | JUnit, Spring Boot Test, H2, Docker 기반 PostgreSQL 통합 테스트 |
| 배포 | GitHub Actions, Docker 멀티 스테이지 빌드, Render Web Service 및 Render Postgres |

하나의 Spring Boot 애플리케이션 안에서 회원, 스터디, 모임, 예약, 지갑을 도메인별 패키지로 분리했습니다. 운영 앱은 Render 내부 네트워크로 PostgreSQL에 연결합니다.

- **CI** — `main` 대상 PR과 `main` 푸시에서 [GitHub Actions](.github/workflows/ci.yml)가 회귀 테스트와 `bootJar` 빌드를 실행합니다. 실패하면 테스트 리포트 업로드를 시도합니다.
- **CD** — Render의 자동 배포 조건을 `After CI Checks Pass`로 설정했습니다. Render는 연결된 커밋의 [Dockerfile](Dockerfile)을 사용해 JDK 21에서 JAR을 다시 빌드하고, JRE 21 이미지에서 비루트 사용자로 실행합니다.

[인프라 구성도 확대](docs/architecture/infrastructure.svg) · [Docker 이미지 기동 및 재생성 검증](docs/container-validation.md)

## 데이터 모델

[전체 ERD 열기 · dbdiagram](https://dbdiagram.io/e/6b21450b772b82138125ef07/6b2148ca33771ee63bdc19b7) · [DBML 원본](docs/architecture/studymate.dbml) · [PostgreSQL 초기 스키마](db/init/001_initial_schema.sql)

전체 16개 테이블 중 주요 관계를 요약했습니다. 연결선은 서비스에서 UUID로 참조하는 **논리 관계**입니다. 초기 SQL에는 물리 외래 키가 선언되어 있지 않습니다.

```mermaid
erDiagram
    members ||--o{ studies : leads
    members ||--o{ study_members : joins
    studies ||--o{ study_members : includes
    studies ||--o{ meeting : schedules
    meeting ||--o{ meeting_participant : invites
    meeting ||--o{ meeting_rsvp : collects
    meeting ||--o| reservation : books
    branches ||--o{ rooms : contains
    rooms ||--o{ reservation : hosts
    reservation ||--o{ reservation_participant : splits
    reservation_participant ||--o| reservation_attendance : records
    members ||--o{ reservation_participant : attends
    members ||--o| wallet : owns
    wallet ||--o{ wallet_transaction : records
```

- **투표 대상과 응답** — `meeting_participant`에 모임의 투표 대상을 기록하고 `meeting_rsvp`에 실제 응답을 저장해 미응답과 불참을 구분합니다.
- **예약과 비용** — `reservation`에 총액을, `reservation_participant`에 각 참석자의 분담액을 기록합니다. `wallet_transaction.reference_id`는 거래 유형에 따라 참조 대상이 달라져 예약 테이블과 직접 연결하지 않았습니다.
- **QR과 출결** — 공용 QR을 스캔해 받은 개인별 입·퇴실 권한과 실제 입·퇴실 시각을 별도로 관리합니다.

<details>
<summary>QR 담당자, 발급 이력, 개인별 출결 관계 펼치기</summary>

```mermaid
erDiagram
    reservation ||--o| reservation_qr_management : configures
    reservation ||--o{ reservation_qr_code : issues
    reservation ||--o{ reservation_participant : includes
    reservation_participant |o--o{ reservation_qr_management : operates
    reservation_participant |o--o{ reservation_qr_management : delegates
    reservation_participant ||--o{ reservation_qr_code : generates
    reservation_participant ||--o{ reservation_attendance_grant : receives
    reservation_participant ||--o| reservation_attendance : records
```

한 예약에 공용 QR을 여러 번 발급할 수 있습니다. 참여자가 받은 개인 권한은 입실용과 퇴실용으로 구분되며, 두 시각은 같은 출결 행에 기록됩니다. 담당자는 스캔 없이 본인 입·퇴실을 처리하는 별도 경로를 사용합니다.

</details>

## 로컬 실행

JDK 21과 Docker Compose가 필요합니다. 아래 예시는 Windows에서 `JAVA_HOME`을 JDK 21로 설정한 뒤 저장소 루트에서 PowerShell 7.2 이상으로 실행합니다.

### 1. PostgreSQL과 앱 시작

새 로컬 DB를 처음 구성하는 예시입니다. 같은 PowerShell 창에서 순서대로 실행합니다.

```powershell
$env:POSTGRES_PASSWORD = Read-Host '로컬 PostgreSQL 비밀번호' -MaskInput
$env:JWT_SECRET = [Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
docker compose up -d postgres
docker compose exec postgres pg_isready -h 127.0.0.1 -U studymate -d studymate
```

DB가 초기화 중이면 마지막 명령만 다시 실행합니다. `accepting connections`가 표시되면 앱을 시작합니다. 기존 Compose 볼륨이 있다면 처음 생성할 때 사용한 DB 비밀번호를 입력해야 합니다.

```powershell
./gradlew.bat bootRun --args="--spring.profiles.active=local"
```

[Compose](compose.yaml)는 PostgreSQL을 `127.0.0.1:5435`에 실행합니다. 로컬에서는 Hibernate의 `ddl-auto=update`가 테이블을 준비합니다. 운영용 초기 SQL은 새로 만든 빈 운영 DB에만 적용합니다.

### 2. 인증 흐름 확인

기본 주소는 `http://localhost:8080`입니다. 회원가입 후 같은 이메일과 비밀번호로 로그인하고 발급된 토큰으로 내 정보를 조회합니다.

<details>
<summary>PowerShell로 로컬 회원가입 → 로그인 → 본인 조회 실행</summary>

앱을 켜 둔 상태에서 새 PowerShell 창에 붙여 넣습니다. 실행할 때마다 로컬 DB에 테스트 회원과 지갑이 한 개씩 생성됩니다.

```powershell
$api = 'http://localhost:8080/api'
$id = [guid]::NewGuid().ToString('N')
$credentials = @{
    email = "demo-$id@example.com"
    password = [guid]::NewGuid().ToString('N')
}
$signup = $credentials + @{ nickname = "demo-$($id.Substring(0, 8))"; activityRegion = 'SEOUL_GANGNAM' }
$member = Invoke-RestMethod -Method Post -Uri "$api/members" -ContentType 'application/json' -Body ($signup | ConvertTo-Json)
$login = Invoke-RestMethod -Method Post -Uri "$api/auth/login" -ContentType 'application/json' -Body ($credentials | ConvertTo-Json)
$me = Invoke-RestMethod -Uri "$api/members/me" -Headers @{ Authorization = "Bearer $($login.accessToken)" }
if (!$member.id -or $me.id -ne $member.id) { throw 'Member ID mismatch' }
$me | Select-Object id, nickname
```

가입한 회원의 ID와 닉네임이 출력되면 인증 흐름을 확인한 것입니다. 새 지갑의 잔액은 0 MC입니다. 예약과 출결까지 확인하려면 위의 `-Suite Mvp` 테스트를 사용하세요.

</details>

앱을 실행한 창에서 `Ctrl+C`로 종료하고 `docker compose stop postgres`로 로컬 DB를 중지합니다. 기존 볼륨의 데이터는 유지됩니다.

## 테스트

앱과 개발용 Compose DB를 미리 실행할 필요가 없습니다. Docker 엔진을 켜고 `JAVA_HOME`을 JDK 21로 지정한 뒤 PowerShell에서 실행합니다.

```powershell
./scripts/test-mvp.ps1 -IncludeRegression
```

[회귀 테스트 스크립트](scripts/test-mvp.ps1)가 임시 PostgreSQL 16 컨테이너에 DB 8개를 준비하고 테스트 종료 후 컨테이너를 정리합니다. Gradle의 `test`만 실행하면 환경변수로 활성화하는 PostgreSQL 통합 테스트가 생략될 수 있습니다.

| 검증 환경 | 확인한 결과 |
| --- | --- |
| Windows 로컬 회귀 테스트 · 2026-12-14 | 269개 통과, 실패·건너뜀 0개. PostgreSQL 통합 테스트 201개 포함 |
| GitHub Actions · [PR #106](https://github.com/chanhongkwak/studymate/pull/106) | Ubuntu에서 테스트와 JAR 빌드 성공, 병합 후 `main` CI 성공 |
| Render 배포 API | 모임 참석 투표 및 마감, 예약 재요청 시 추가 차감 방지, 별도 예약 취소와 전액 환불 확인 |
| [Render QR 출결 검증](docs/attendance-validation.md) · 2026-12-17 | QR 담당자 1명과 스터디원 2명의 입실·퇴실 기록을 각 계정으로 다시 조회해 **3명 모두 정상 출석(`PRESENT`)** 확인 |

로컬 HTML 리포트는 `build/reports/tests/test/index.html`에서 확인할 수 있습니다.

배포 환경에서 예약 시간 전 QR 열기가 차단되는지 먼저 확인했습니다. 정상 출결은 별도 테스트 모임과 예약의 시간을 당일 22~23시(KST)로 조정해 검증했습니다. 입실·퇴실 시각은 배포 API가 실제 요청을 받은 시각에 기록했습니다.

## 문제 해결 기록

| 질문 | 상세 문서 |
| --- | --- |
| 예약 재시도와 다른 스터디의 예약 경쟁은 왜 다르게 처리할까? | [잠금 범위와 지갑 거래 멱등성](docs/troubleshooting/reservation-idempotency.md) |
| 탈퇴와 위임이 다른 테이블을 수정하는데 왜 같은 회원을 잠글까? | [회원 탈퇴와 스터디장 위임](docs/troubleshooting/member-concurrency.md) |
| 로컬에서 생성되던 테이블이 빈 운영 DB에서는 왜 없었을까? | [프로필 분리와 초기 스키마 검증](docs/troubleshooting/production-config.md) |
| Windows에서 컨테이너가 남은 원인은 무엇이었을까? | [PowerShell과 Ubuntu CI 호환성](docs/troubleshooting/ci-environment.md) |
