param(
    [switch]$IncludeRegression,
    [string]$JavaHome = $env:JAVA_HOME,
    [ValidateSet('Mvp', 'Meeting', 'MemberStudy')]
    [string]$Suite = 'Mvp'
)

$ErrorActionPreference = 'Stop'
$repository = Split-Path -Parent $PSScriptRoot
$suiteConfig = @{
    Mvp = @{ Label = 'issue96'; Database = 'mvp_flow_test'; Package = 'mvp'; Port = 15441 }
    Meeting = @{ Label = 'issue42'; Database = 'meeting_api_test'; Package = 'meeting'; Port = 15442 }
    MemberStudy = @{ Label = 'member-study'; Database = 'member_study_test'; Package = 'memberstudy'; Port = 15443 }
}[$Suite]
$issue = $suiteConfig.Label
$primaryDatabase = $suiteConfig.Database
$package = $suiteConfig.Package
$containerName = "studymate-${issue}-" + [guid]::NewGuid().ToString('N').Substring(0, 12)
$containerId = $null
$savedEnvironment = @{}
foreach ($name in @('JAVA_HOME', 'MVP_PG_TEST', 'MEETING_PG_TEST', 'MEMBER_STUDY_PG_TEST', 'RESERVATION_PG_TEST', 'WALLET_PG_TEST')) {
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
    if ($IncludeRegression) { $ports = @($ports + @(55436, 55437, 15438, 55439, 15440, 15441, 15442, 15443) | Sort-Object -Unique) }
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
        & docker exec $containerId pg_isready -U postgres -d $primaryDatabase *> $null
        if ($LASTEXITCODE -eq 0) { $ready = $true; break }
        Start-Sleep -Milliseconds 500
    }
    if (!$ready) { throw 'Temporary PostgreSQL did not become ready.' }

    $env:MVP_PG_TEST = if ($Suite -eq 'Mvp') { 'true' } else { 'false' }
    $env:MEETING_PG_TEST = if ($Suite -eq 'Meeting') { 'true' } else { 'false' }
    $env:MEMBER_STUDY_PG_TEST = if ($Suite -eq 'MemberStudy') { 'true' } else { 'false' }
    $env:RESERVATION_PG_TEST = 'false'
    $env:WALLET_PG_TEST = 'false'
    $gradleArguments = @('test', '--rerun-tasks', '--console=plain', '--tests', "com.studymate.${package}.*")
    if ($IncludeRegression) {
        foreach ($database in @('wallet_test', 'reservation_test', 'reservation_read_test',
                'reservation_cancel_test', 'reservation_qr_test', 'mvp_flow_test', 'meeting_api_test', 'member_study_test')) {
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

    & $gradleWrapper @gradleArguments

    if ($LASTEXITCODE -ne 0) { throw 'Tests failed. See build/reports/tests/test/index.html.' }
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
