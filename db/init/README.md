# 최초 운영 스키마

`001_initial_schema.sql`은 PostgreSQL 16의 **새로운 빈 DB에 한 번만** 적용한다.
회원·스터디·모임·예약·출결·지갑 등 현재 엔티티에 대응하는 테이블 16개와
기본키, UNIQUE, CHECK 제약을 포함한다. 데이터, 비밀번호, 소유자와 권한 설정은 포함하지 않는다.
기본키와 UNIQUE의 지원 인덱스는 PostgreSQL이 생성한다.
현재 매핑의 UUID 참조 컬럼에 임의로 외래키나 추가 인덱스를 도입하지 않았다.

## 적용 순서

1. 운영용 DB와 계정을 준비한다. DB 생성과 계정 권한 부여는 이 파일의 범위 밖이다.
2. 적용 대상이 빈 DB인지 확인한다. 기존 개발/운영 DB에는 이 초기 SQL을 실행하지 않는다.
3. PostgreSQL 클라이언트의 PGHOST, PGPORT, PGDATABASE, PGUSER 및 별도 인증 정보를 설정한 뒤 실행한다.

```text
psql -X -v ON_ERROR_STOP=1 --single-transaction -f db/init/001_initial_schema.sql
```

오류가 나면 전체 트랜잭션을 롤백한다. 테이블 생성에 IF NOT EXISTS를 쓰지 않아
기존 테이블과 충돌하면 실패한다. public 스키마는 새 PostgreSQL DB에도 기본으로
존재할 수 있으므로 그 생성에만 IF NOT EXISTS를 사용한다.

4. 앱 실행 환경에 아래 값을 설정한다. 실제 비밀값은 커밋하지 않는다.

| 변수 | 용도 |
|---|---|
| SPRING_PROFILES_ACTIVE | prod |
| DB_URL | jdbc:postgresql://호스트:포트/DB이름 |
| DB_USERNAME | 앱 DB 계정 |
| DB_PASSWORD | 앱 DB 비밀번호 |
| JWT_SECRET | 충분히 무작위인 키 문자열. 현재 코드는 UTF-8 바이트로 사용하며 최소 32바이트 필요 |

5. Java 21로 빌드된 JAR를 실행한다. prod의 ddl-auto는 validate로 유지한다.

```text
java -jar build/libs/studymate-0.0.1-SNAPSHOT.jar
```

스키마 SQL은 앱 실행 때 자동 적용되지 않는다. 이미 적용한 DB의 구조 변경은
별도 변경 SQL로 관리한다. 초기 운영자·시설·MC 데이터도 별도 준비 대상이다.

## 기존 수동 SQL과 관계

- `20261005_expand_study_member_status.sql`의 CANCELED 상태는 초기 CHECK에 포함되어 있다.
- `20261102_meeting_response_policy.sql`의 마감 관련 컬럼, 참여자 테이블 및 UNIQUE는 포함되어 있다.
- 과거 제안 취소·응답 삭제 등의 데이터 보정은 빈 DB에 필요하지 않으므로 포함하지 않았다.
- excluded_at_closure는 현재 엔티티에 맞춘 NOT NULL 컬럼이다. 과거 ALTER의
  DEFAULT false는 기존 행 보정에 쓰였으며 이 초기 파일에는 없다. 앱이 값을 저장한다.
- 초기 SQL 적용 뒤 과거 수동 SQL을 순서대로 다시 실행하지 않는다.

## 개발 DB를 사용하지 않는 검증

PowerShell 7, Java 21, Docker Desktop이 필요하다.

```powershell
$env:JAVA_HOME='C:\Users\User\.jdks\ms-21.0.10'
.\gradlew.bat bootJar --console=plain
.\scripts\test-prod-schema.ps1 -JavaHome $env:JAVA_HOME
```

검증 스크립트는 고유 이름의 PostgreSQL 16 컨테이너, tmpfs, 무작위 루프백 포트를
사용한다. 상속된 Spring/DB/JWT 환경변수와 JVM 주입 옵션을 제거하고 임시 값으로
실제 prod JAR를 실행한다. 개발 Compose나 기존 볼륨은 사용하지 않는다.

- 빈 DB에서는 validate로 기동 실패
- 저장된 SQL 적용 뒤 prod 기동 성공
- 실제 HTTP 회원가입(201), 로그인(200), 본인 조회(200)
- 앱만 종료·재시작한 뒤 동일 회원 로그인·조회 및 지갑 유지
- 임시 DB에서 필수 컬럼을 제거하면 validate로 기동 실패
- 종료 시 소유한 앱 프로세스와 컨테이너 제거. 로그는 build/prod-schema/에 보관

검증 중 자동 마감 스케줄러는 비활성화한다. 모든 MVP API 흐름이나 운영 권한,
HTTPS, 백업/복구를 검증하는 스크립트는 아니다. validate도 모든 DB 제약을 검사하지 않는다.

초기 파일은 별도 schema_source DB에서 현재 JPA의 create 결과를 pg_dump --schema-only로
추출하고 검토했다. 재생성 옵션 `-GenerateSchema`는 기존 초기 파일이 있으면 거부한다.
실제 검증 DB에서는 create/update를 사용하지 않는다.

## 검증 결과 (2026-12-09)

Java 21, PostgreSQL 16에서 위 스크립트의 모든 검증이 통과했다.
초기 SQL은 테이블 16개, 기본키 16개, UNIQUE 12개, CHECK 14개를 포함한다.
별도로 `scripts/test-mvp.ps1 -Suite MemberStudy -IncludeRegression`을 실행해
기존 MVP 회귀 및 설정 테스트 268개가 실패·오류·스킵 없이 통과했다.
이 회귀 테스트는 각 테스트의 create-drop DB를 사용하며, 초기 SQL 적용 검증은
위 prod 스크립트가 별도로 수행한다. 임시 컨테이너는 검증 후 제거했다.
