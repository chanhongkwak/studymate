# Windows와 Ubuntu에서 같은 PostgreSQL 회귀 테스트 실행하기

[PR #106](https://github.com/chanhongkwak/studymate/pull/106)에서 로컬의 [테스트 스크립트](../../scripts/test-mvp.ps1)를 GitHub Actions에서도 실행하도록 구성했다. 이 과정에서 Windows PowerShell 5.1에서 컨테이너를 조회할 때 발생한 오류를 해결하고, Ubuntu에서 Gradle을 실행할 수 있도록 실행 파일과 권한 처리를 변경했다.

## Windows에서 컨테이너 생성 직후 테스트가 중단된 이유

처음에는 Windows의 실행 정책이 스크립트 로딩을 막아 `PSSecurityException`이 발생했다. 현재 PowerShell 세션에만 `RemoteSigned`를 적용해 스크립트를 실행하자 Docker 버전이 출력된 뒤 다음 오류가 발생했다.

```text
template parsing error: template: :1: function "studymate" not defined
```

오류가 발생한 곳은 Gradle 실행 전, 방금 만든 컨테이너의 ID와 라벨을 확인하는 구문이었다.

```powershell
docker inspect --format '{{.Id}} {{index .Config.Labels "studymate.test"}}' $containerName
```

Windows PowerShell 5.1에서 이 명령을 재현했을 때 Docker에 전달된 템플릿에서 라벨 이름을 감싼 큰따옴표가 유지되지 않았다. Docker는 `studymate`를 문자열 대신 함수로 해석했다.

이때 이미 컨테이너는 실행 중이었다. 정리에 사용할 `$containerId`를 저장하기 전에 실패해서 `finally`에서도 삭제하지 못했고, 테스트 포트 8개가 계속 점유됐다. 이름과 라벨, 이미지, 임시 저장소를 대조해 해당 테스트 컨테이너만 삭제한 뒤 재시도했다.

### 해결: Docker가 반환한 JSON에서 라벨 조회

```powershell
$info = docker inspect --type container $containerName |
    ConvertFrom-Json

if ($LASTEXITCODE -eq 0 -and
    $info.Config.Labels.'studymate.test' -eq $issue -and
    $info.Id -match '^[a-f0-9]{64}$') {
    $containerId = $info.Id
}
```

이제 PowerShell이 JSON 속성에서 라벨을 읽는다. 점이 들어간 `'studymate.test'`를 하나의 속성 이름으로 지정하므로 Docker에 중첩된 따옴표를 전달할 필요가 없다. 라벨과 ID 형식이 일치할 때만 ID를 저장하고, 종료 시 해당 ID로 컨테이너를 정리한다.

## Ubuntu에서 Gradle을 실행하기 위해 바꾼 부분

기존 스크립트는 Windows 배치 파일인 `gradlew.bat`을 직접 호출했다. 또한 저장소에 기록된 `gradlew`의 Git 모드는 `100644`로 실행 권한이 없었다. 첫 Ubuntu 실행 전에 두 차이를 모두 반영했다.

| 항목 | Windows 로컬 | GitHub Actions Ubuntu |
| --- | --- | --- |
| 스크립트 실행 환경 | Windows PowerShell 5.1 | 워크플로에서 `shell: pwsh` 지정 |
| Gradle Wrapper | `.\gradlew.bat` | `chmod +x` 후 `./gradlew` |
| JDK 21 경로 | `-JavaHome` 인자 또는 `JAVA_HOME` | `actions/setup-java`가 설정한 `JAVA_HOME` |

[CI 워크플로](../../.github/workflows/ci.yml)는 다음 단계로 로컬과 같은 테스트 절차를 호출한다.

```yaml
- name: Run all tests
  shell: pwsh
  run: ./scripts/test-mvp.ps1 -IncludeRegression
```

`-IncludeRegression`을 지정하면 스크립트가 임시 PostgreSQL 16 컨테이너 하나에 테스트 DB 8개를 준비하고 통합 테스트 활성화 변수 5개를 설정한다. 이 변수가 빠지면 조건부 테스트가 건너뛰어질 수 있다. [기동 테스트](../../src/test/java/com/studymate/member/StudymateApplicationTests.java)도 H2와 테스트 전용 JWT 키로 분리해 실행 대상에 포함했다.

Gradle이 실패하면 스크립트가 종료 코드를 확인해 예외를 던진다. 테스트가 성공하면 같은 작업 디렉터리에서 `bootJar`를 실행하고, 앞 단계가 실패하면 HTML과 XML 리포트 업로드를 시도한다.

### 빌드 성공과 테스트 누락을 구분하는 방법

스크립트가 `--tests`로 패키지를 선택하므로 새 최상위 패키지를 추가할 때는 회귀 테스트 목록도 확인해야 한다. 아래 명령은 전체 회귀 실행 직후 Gradle XML에서 클래스별 실행 건수와 건너뛴 건수를 보여준다. 다른 테스트를 실행하면 리포트가 교체될 수 있다.

```powershell
Get-ChildItem ./build/test-results/test/TEST-*.xml | ForEach-Object {
    ([xml](Get-Content $_.FullName -Raw -Encoding utf8)).testsuite
} | Select-Object name, tests, failures, errors, skipped
```

## 검증 결과와 범위

| 환경 | 확인한 결과 |
| --- | --- |
| Windows 로컬 | 1분 6초 만에 회귀 테스트 완료. XML 기준 269개 통과, 실패·오류·건너뜀 0개. PostgreSQL 통합 테스트 201개 포함. 종료 후 임시 컨테이너 삭제 확인 |
| Ubuntu, PR #106 | `Run all tests`와 `Build application` 성공. 전체 Job은 1분 59초 소요 |
| Ubuntu, main 병합 후 | [병합 커밋](https://github.com/chanhongkwak/studymate/commit/6a0fe61)의 Push 워크플로 성공 |

269개는 로컬 XML에서 집계한 수치다. GitHub에서는 성공한 단계와 실행 시간을 확인했다. 실패 시에만 리포트를 업로드하도록 설정했으므로 이 두 성공 기록으로는 Ubuntu의 정확한 테스트 건수나 실패 리포트 업로드 동작까지 확인할 수 없다.
