param(
    [switch]$IncludeRegression,
    [string]$JavaHome = $env:JAVA_HOME,
    [ValidateSet('Mvp', 'Meeting', 'MemberStudy', 'LockLab')]
    [string]$Suite = 'Mvp'
)

$ErrorActionPreference = 'Stop'
$repository = Split-Path -Parent $PSScriptRoot
$suiteConfig = @{
    Mvp = @{ Label = 'issue96'; Database = 'mvp_flow_test'; Package = 'mvp'; Port = 15441 }
    Meeting = @{ Label = 'issue42'; Database = 'meeting_api_test'; Package = 'meeting'; Port = 15442 }
    MemberStudy = @{ Label = 'member-study'; Database = 'member_study_test'; Package = 'memberstudy'; Port = 15443 }
    LockLab = @{ Label = 'lock-lab'; Database = 'studymate_lock_lab'; Package = 'reservation'; Port = 55448 }
}[$Suite]
$runLockLab = $IncludeRegression -or $Suite -eq 'LockLab'
$lockTest = 'com.studymate.reservation.LockOrderPostgresIntegrationTest'
$issue = $suiteConfig.Label
$primaryDatabase = $suiteConfig.Database
$package = $suiteConfig.Package
$containerName = "studymate-${issue}-" + [guid]::NewGuid().ToString('N').Substring(0, 12)
$containerId = $null
$savedEnvironment = @{}
foreach ($name in @('JAVA_HOME', 'MVP_PG_TEST', 'MEETING_PG_TEST', 'MEMBER_STUDY_PG_TEST', 'RESERVATION_PG_TEST', 'WALLET_PG_TEST',
        'STUDYMATE_LOCK_LAB', 'LOCK_LAB_PASSWORD')) {
    $savedEnvironment[$name] = [Environment]::GetEnvironmentVariable($name, 'Process')
}

function Invoke-Docker {
    param([string[]]$DockerArguments)
    $result = & docker @DockerArguments
    if ($LASTEXITCODE -ne 0) { throw "Docker failed: $($DockerArguments -join ' ')" }
    return $result
}

Push-Location $repository
try {
    if ($JavaHome) { $env:JAVA_HOME = $JavaHome }
    Invoke-Docker -DockerArguments @('info', '--format', '{{.ServerVersion}}') | Out-Host
    $ports = @($suiteConfig.Port)
    if ($IncludeRegression) { $ports = @($ports + @(55436, 55437, 15438, 55439, 15440, 15441, 15442, 15443, 55448) | Sort-Object -Unique) }
    $dockerArguments = @('run', '--detach', '--name', $containerName,
        '--label', "studymate.test=$issue", '--tmpfs', '/var/lib/postgresql/data',
        '-e', "POSTGRES_DB=$primaryDatabase", '-e', 'POSTGRES_HOST_AUTH_METHOD=trust')
    foreach ($port in $ports) { $dockerArguments += @('-p', "127.0.0.1:${port}:5432") }
    $dockerArguments += 'postgres:16'
    # Fixed isolated ports are required by the existing tests. Docker refuses occupied ports.
    # Record ownership immediately, including a container created before a port-bind failure.
    $runOutput = & docker @dockerArguments
    $runExitCode = $LASTEXITCODE
    $info = docker inspect --type container $containerName |
        ConvertFrom-Json

    if ($LASTEXITCODE -eq 0 -and
        $info.Config.Labels.'studymate.test' -eq $issue -and
        $info.Id -match '^[a-f0-9]{64}$') {
        $containerId = $info.Id
    }
    if ($runExitCode -ne 0 -or !$containerId) { throw 'Could not create the isolated PostgreSQL container.' }
    Write-Host "Temporary PostgreSQL: $containerName ($containerId)"

    $ready = $false
    for ($attempt = 0; $attempt -lt 60; $attempt++) {
        & docker exec $containerId pg_isready -h 127.0.0.1 -U postgres -d $primaryDatabase *> $null
        if ($LASTEXITCODE -eq 0) { $ready = $true; break }
        Start-Sleep -Milliseconds 500
    }
    if (!$ready) { throw 'Temporary PostgreSQL did not become ready.' }

    $env:MVP_PG_TEST = if ($Suite -eq 'Mvp') { 'true' } else { 'false' }
    $env:MEETING_PG_TEST = if ($Suite -eq 'Meeting') { 'true' } else { 'false' }
    $env:MEMBER_STUDY_PG_TEST = if ($Suite -eq 'MemberStudy') { 'true' } else { 'false' }
    $env:RESERVATION_PG_TEST = 'false'
    $env:WALLET_PG_TEST = 'false'
    $env:STUDYMATE_LOCK_LAB = if ($runLockLab) { 'true' } else { 'false' }
    # The disposable container uses trust authentication, just like the other suites.
    if ($runLockLab) { $env:LOCK_LAB_PASSWORD = 'unused-in-disposable-container' }
    $filter = if ($Suite -eq 'LockLab' -and !$IncludeRegression) { $lockTest } else { "com.studymate.${package}.*" }
    $gradleArguments = @('test', '--rerun-tasks', '--console=plain', '--tests', $filter)
    if ($IncludeRegression) {
        foreach ($database in @('wallet_test', 'reservation_test', 'reservation_read_test',
                'reservation_cancel_test', 'reservation_qr_test', 'mvp_flow_test', 'meeting_api_test', 'member_study_test',
                'studymate_lock_lab')) {
            if ($database -eq $primaryDatabase) { continue }
            Invoke-Docker -DockerArguments @('exec', $containerId, 'createdb', '-U', 'postgres', $database) | Out-Host
        }
        $env:RESERVATION_PG_TEST = 'true'
        $env:WALLET_PG_TEST = 'true'
        $env:MVP_PG_TEST = 'true'
        $env:MEETING_PG_TEST = 'true'
        $env:MEMBER_STUDY_PG_TEST = 'true'
        foreach ($regressionPackage in @('reservation', 'wallet', 'auth', 'global', 'mvp', 'meeting', 'memberstudy', 'member')) {
            if ($regressionPackage -eq $package) { continue }
            $gradleArguments += @('--tests', "com.studymate.${regressionPackage}.*")
        }
    }

    $gradleWrapper = if ($IsLinux -or $IsMacOS) {
        './gradlew'
    } else {
        '.\gradlew.bat'
    }

    if ($IsLinux -or $IsMacOS) {
        & chmod +x $gradleWrapper

        if ($LASTEXITCODE -ne 0) {
            throw 'Failed to grant Gradle Wrapper execute permission.'
        }
    }

    if ($runLockLab) {
        $report = Join-Path $repository "build/test-results/test/TEST-$lockTest.xml"
        if (Test-Path -LiteralPath $report) { Remove-Item -LiteralPath $report }
    }
    & $gradleWrapper @gradleArguments

    if ($LASTEXITCODE -ne 0) { throw 'Tests failed. See build/reports/tests/test/index.html.' }
    if ($runLockLab) {
        # Gradle can succeed with @EnabledIfEnvironmentVariable tests skipped.
        $suiteResult = ([xml](Get-Content -LiteralPath $report -Raw -Encoding utf8)).testsuite
        $expected = @('oppositeOrderAbortsOneTransaction', 'memberIdOrderWaitsThenBothCommit',
                      'differentRoomsStillWaitOnSameBranch')
        $executed = @($suiteResult.testcase | ForEach-Object { $_.name -replace '\(\)$', '' })
        if ($suiteResult.name -ne $lockTest -or $suiteResult.skipped -ne '0' -or
            $suiteResult.failures -ne '0' -or $suiteResult.errors -ne '0' -or
            @($expected | Where-Object { $_ -notin $executed }).Count -gt 0) {
            throw "Lock lab incomplete. Check $report for skipped, missing or failed tests."
        }
        Write-Host "PostgreSQL lock tests passed: $($suiteResult.tests) (skipped: 0)"
    }
} finally {
    try {
        if ($containerId) {
            # Delete only the unique, labelled container this invocation created, never Compose services.
            Invoke-Docker -DockerArguments @('rm', '--force', '--volumes', $containerId) | Out-Host
        }
    } finally {
        foreach ($name in $savedEnvironment.Keys) {
            [Environment]::SetEnvironmentVariable($name, $savedEnvironment[$name], 'Process')
        }
        Pop-Location
    }
}
