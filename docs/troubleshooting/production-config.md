# 로컬에서는 생성되던 테이블이 운영 DB에서는 왜 없었을까?

첫 배포를 준비하며 빈 PostgreSQL 16에 `prod` 프로필로 애플리케이션을 실행했다. 임시 DB에서 다음 오류로 기동이 중단됐다.

```text
Schema validation: missing table [branches]
```

DB 접속에는 성공했지만 Hibernate가 엔티티에 대응하는 테이블을 찾지 못했다. 로컬에서는 Hibernate가 기동 시 테이블을 생성할 수 있었고, 운영에서는 미리 준비된 스키마를 검사하도록 설정했기 때문이다.

## 환경별로 스키마 관리 방식을 분리한 이유

[PR #102](https://github.com/chanhongkwak/studymate/pull/102) 이전에는 공통 설정에 `ddl-auto: update`가 있었다. 이 설정을 운영에도 적용하면 애플리케이션을 배포할 때 엔티티 변경에 따라 DB 구조까지 변경될 수 있다. 운영에서는 적용할 SQL을 먼저 검토하고, 기동 시에는 매핑에 필요한 구조가 준비됐는지 확인하도록 분리했다.

| 설정 파일 | 책임 | Hibernate 동작 |
| --- | --- | --- |
| [application.yaml](../../src/main/resources/application.yaml) | 앱 이름과 JWT 만료 시간 등 공통값 | 공통 DDL 정책을 지정하지 않음 |
| [application-local.yaml](../../src/main/resources/application-local.yaml) | 로컬 PostgreSQL 주소와 계정, `POSTGRES_PASSWORD`, `JWT_SECRET` | `update`로 누락된 테이블 등을 생성하거나 갱신 |
| [application-prod.yaml](../../src/main/resources/application-prod.yaml) | `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`, `JWT_SECRET`을 외부에서 주입 | `validate`로 매핑을 검사하고 불일치 시 기동 중단 |

Render에서는 `SPRING_PROFILES_ACTIVE=prod`로 운영 설정을 선택한다. [ProductionDatabaseConfigValidator](../../src/main/java/com/studymate/global/config/ProductionDatabaseConfigValidator.java)는 운영 DB 접속 설정의 빈 값을 거부한다. [JwtTokenProvider](../../src/main/java/com/studymate/auth/infrastructure/JwtTokenProvider.java)는 프로필과 관계없이 공백 키와 UTF-8 기준 32바이트 미만의 키를 거부한다.

## 최초 배포 순서

1. PostgreSQL에 빈 데이터베이스를 준비한다. 이 단계에서 애플리케이션 테이블은 아직 없다.
2. 접속 대상을 확인한 뒤 [001_initial_schema.sql](../../db/init/001_initial_schema.sql)을 **새 빈 DB에 한 번만** 적용한다. 이 파일은 기존 DB 안에 테이블 16개와 제약조건 등을 만든다.
3. 운영 환경변수를 지정하고 앱을 시작한다. Hibernate가 스키마를 검증한 뒤 기동한다.

초기 SQL은 임시 DB에 JPA 매핑으로 만든 구조를 `pg_dump --schema-only --no-owner --no-privileges`로 추출한 것이다. 회원 데이터나 기존 DB의 소유권·권한은 복사하지 않는다. 적용 시 `psql`의 `ON_ERROR_STOP=1`과 `--single-transaction`을 함께 사용하면 중간에 오류가 발생했을 때 일부 변경만 남는 일을 피할 수 있다.

기존 DB에 초기 SQL을 반복 적용하거나 초기화 후 과거 `db/manual` 스크립트를 일괄 실행하지 않는다. 이후 엔티티 변경에 필요한 DDL은 별도로 준비한다. `validate`는 변경 SQL을 적용하지 않으며 모든 인덱스와 제약조건의 일치까지 보장하지 않는다.

## 검증 결과

Windows에서 Docker Desktop의 Linux 엔진을 실행하고 `JAVA_HOME`을 JDK 21로 지정한다. 저장소 루트의 PowerShell 7.3 이상에서 다음 명령을 순서대로 실행한다. 기존 초기 SQL을 검증하므로 `-GenerateSchema` 옵션은 사용하지 않는다.

```powershell
./gradlew.bat bootJar
./scripts/test-prod-schema.ps1
```

[운영 스키마 검증 스크립트](../../scripts/test-prod-schema.ps1)는 일회용 PostgreSQL 16 컨테이너에서 실제 JAR을 실행한다. 아래 실패 사례는 배포 전 검증을 위해 임시 DB에서 의도적으로 만든 조건이다.

| 검증 조건 | 이전 실행 로그에서 확인한 결과 |
| --- | --- |
| 초기 SQL 적용 전 | `missing table [branches]`로 기동 실패 |
| 초기 SQL 적용 후 | `Started StudymateApplication` 확인 |
| 같은 DB를 유지한 채 앱 재시작 | 재기동 성공 |
| 임시 DB에서 `members.nickname` 제거 후 재기동 | `missing column [nickname] in table [members]`로 기동 실패 |

스크립트는 재시작 전후에 로그인과 내 정보 조회로 회원 ID를 비교하고 지갑 한 건이 유지되는지도 검사한다. 실제 Render 배포에서는 초기 SQL 적용 후 테이블 16개를 확인했고, 이후 웹 서비스가 정상 기동했다.

설정 자체는 [ProductionConfigurationTest](../../src/test/java/com/studymate/global/config/ProductionConfigurationTest.java)에서 필수 환경변수 누락·공백, 짧은 JWT 키, 프로필별 DDL 정책을 검사한다. 이 테스트는 실제 DB에 접속하지 않으므로 초기 SQL과 엔티티가 호환되는지는 위 기동 검증에서 확인한다.
