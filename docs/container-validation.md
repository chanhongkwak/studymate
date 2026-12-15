# 앱 이미지 실행 검증

Windows의 PowerShell 7.3 이상과 Docker Desktop의 Linux 엔진을 사용한다. 저장소 루트에서 먼저 [Dockerfile](../Dockerfile)로 현재 소스를 빌드한 뒤 [검증 스크립트](../scripts/test-app-container.ps1)를 실행한다.

```powershell
docker build -t studymate:local .
.\scripts\test-app-container.ps1
```

성공 시 마지막에 `PASS: app container removed/recreated; identical member and wallet rows preserved`와 결과 폴더가 출력된다.

스크립트는 기존 이미지 ID를 고정해 실행한다. 이미지를 재빌드하거나 푸시하지 않는다.
다른 이미지를 검증하려면 `-Image <이미지 이름>`을 지정한다.

## 검증 과정

1. 고유 이름과 라벨을 가진 전용 Docker 네트워크 및 PostgreSQL 16 컨테이너 생성.
   DB는 tmpfs를 사용하고 호스트 포트를 공개하지 않는다. 개발 Compose/볼륨은 사용하지 않는다.
2. 빈 container_test DB에 `db/init/001_initial_schema.sql` 적용.
3. 앱 컨테이너에 prod 프로필, 임시 DB 계정·암호와 JWT 키 주입.
   DB 주소는 `jdbc:postgresql://test-db:5432/container_test`이며 test-db는 전용 네트워크 별칭이다.
4. prod 기동과 비루트 UID 확인. HTTP 포트는 무작위 루프백 포트에만 공개.
5. HTTP 회원가입 201, 로그인 200, 본인 조회 200 확인. 회원·지갑 각 1행 저장 확인.
6. 앱 컨테이너를 정지하고 삭제한 뒤 같은 이미지로 새로운 컨테이너 생성.
   DB 컨테이너와 JWT 키는 유지한다.
7. 재로그인·조회, 동일 회원 ID, 회원·지갑 전체 행 내용 유지 및 스키마 컬럼 목록 유지 확인.
8. finally에서 생성한 컨테이너와 네트워크만 제거. 결과 및 로그는
   `build/container-test/<고유 실행 이름>/`에 저장한다. 응답 토큰이나 실제 암호는 보고서에 기록하지 않는다.

이 검증은 앱 컨테이너 재생성에 대한 데이터 유지 검증이다. tmpfs DB를 사용하므로
DB 컨테이너 재생성·호스트 재부팅 후 영속성 또는 백업/복구를 검증하지 않는다.
자동 마감 스케줄러는 테스트 중 비활성화한다. 이미지 빌드는 단위·통합 테스트를 실행하지 않으며,
전체 회귀 테스트 및 운영 서버 배포는 별도 작업이다.
