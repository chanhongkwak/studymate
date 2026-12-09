# 운영 필수 설정 테스트

## 파일별 역할

- `../../auth/infrastructure/JwtTokenProviderTest.java` (패키지: `com.studymate.auth.infrastructure`):
  기존 JWT 생성자 테스트. null·공백·키 바이트 길이 경계를 검사한다.
- `ProductionDatabaseConfigValidatorTest.java`: 운영 DB 검증 생성자를 직접 호출한다.
  URL·계정·비밀번호 각각 null, 빈 문자열, 공백, 탭, 줄바꿈을 거부하고
  세 값이 모두 있으면 통과하는지 확인한다. DB 인증 성공 여부를 검사하지 않는다.
- `ProductionConfigurationTest.java`: 실제 공통 및 프로필 YAML을 로드하고
  JWT와 운영 DB 검증 빈만 생성한다. prod 설정값 주입, 필수 변수 누락·공백,
  짧은 JWT 키의 컨텍스트 초기화 실패, local에서 운영 검증 비활성화를 확인한다.
  머신의 환경변수·시스템 속성은 제거하고 테스트 전용 값만 사용한다.

설정 테스트에는 DataSource 자동 설정, JPA, 서버, 스케줄러가 없다.
실제 운영 애플리케이션 기동이나 DB 연결보다 먼저 검증이 수행됨을 보장하는
테스트는 아니다. 실제 prod 기동·스키마 검증·재시작 후 데이터 유지 검증은
별도 임시 PostgreSQL에서 수행해야 한다.

## 실행 (Java 21)

```powershell
.\gradlew.bat test --tests 'com.studymate.auth.infrastructure.JwtTokenProviderTest' --tests 'com.studymate.global.config.*Test' --console=plain
```

필터 없는 전체 테스트는 실행하지 않는다. 결과는
`build/reports/tests/test/index.html`에서 확인한다.
