param(
    [switch]$IncludeRegression,
    [string]$JavaHome = $env:JAVA_HOME
)

$ErrorActionPreference = 'Stop'
$repository = Split-Path -Parent $PSScriptRoot
$containerName = 'studymate-issue96-' + [guid]::NewGuid().ToString('N').Substring(0, 12)
$containerId = $null
$savedEnvironment = @{}
foreach ($name in @('JAVA_HOME', 'MVP_PG_TEST', 'RESERVATION_PG_TEST', 'WALLET_PG_TEST')) {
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
    $ports = @(15441)
    if ($IncludeRegression) { $ports += @(55436, 55437, 15438, 55439, 15440) }
    $dockerArguments = @('run', '--detach', '--name', $containerName,
        '--label', 'studymate.test=issue96', '--tmpfs', '/var/lib/postgresql/data',
        '-e', 'POSTGRES_DB=mvp_flow_test', '-e', 'POSTGRES_HOST_AUTH_METHOD=trust')
    foreach ($port in $ports) { $dockerArguments += @('-p', "127.0.0.1:${port}:5432") }
    $dockerArguments += 'postgres:16'
    # Fixed isolated ports are required by the existing tests. Docker refuses occupied ports.
    # Record ownership immediately, including a container created before a port-bind failure.
    $runOutput = & docker @dockerArguments
    $runExitCode = $LASTEXITCODE
    $candidate = & docker inspect --format '{{.Id}} {{index .Config.Labels "studymate.test"}}' $containerName 2>$null
    if ($LASTEXITCODE -eq 0 -and $candidate -match '^([a-f0-9]{64}) issue96$') {
        $containerId = $Matches[1]
    }
    if ($runExitCode -ne 0 -or !$containerId) { throw 'Could not create the isolated PostgreSQL container.' }
    Write-Host "Temporary PostgreSQL: $containerName ($containerId)"

    $ready = $false
    for ($attempt = 0; $attempt -lt 60; $attempt++) {
        & docker exec $containerId pg_isready -U postgres -d mvp_flow_test *> $null
        if ($LASTEXITCODE -eq 0) { $ready = $true; break }
        Start-Sleep -Milliseconds 500
    }
    if (!$ready) { throw 'Temporary PostgreSQL did not become ready.' }

    $env:MVP_PG_TEST = 'true'
    $env:RESERVATION_PG_TEST = 'false'
    $env:WALLET_PG_TEST = 'false'
    $gradleArguments = @('test', '--rerun-tasks', '--console=plain', '--tests', 'com.studymate.mvp.*')
    if ($IncludeRegression) {
        foreach ($database in @('wallet_test', 'reservation_test', 'reservation_read_test',
                'reservation_cancel_test', 'reservation_qr_test')) {
            Invoke-Docker -DockerArguments @('exec', $containerId, 'createdb', '-U', 'postgres', $database) | Out-Host
        }
        $env:RESERVATION_PG_TEST = 'true'
        $env:WALLET_PG_TEST = 'true'
        foreach ($package in @('reservation', 'wallet', 'auth', 'global')) {
            $gradleArguments += @('--tests', "com.studymate.${package}.*")
        }
    }
    # Never run unfiltered `test`: StudymateApplicationTests inherits the development datasource.
    & .\gradlew.bat @gradleArguments
    if ($LASTEXITCODE -ne 0) { throw 'MVP tests failed. See build/reports/tests/test/index.html.' }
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
