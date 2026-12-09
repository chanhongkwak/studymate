param(
    [string]$JavaHome = $env:JAVA_HOME,
    [switch]$GenerateSchema
)

$ErrorActionPreference = 'Stop'
$repository = Split-Path -Parent $PSScriptRoot
$containerName = 'studymate-prod-schema-' + [guid]::NewGuid().ToString('N').Substring(0, 12)
$containerId = $null
$apps = [System.Collections.Generic.List[object]]::new()
$password = [guid]::NewGuid().ToString('N')
$secret = [guid]::NewGuid().ToString('N') + [guid]::NewGuid().ToString('N')
$runDirectory = Join-Path $repository ('build/prod-schema/' + $containerName)
New-Item -ItemType Directory -Path $runDirectory -Force | Out-Null
$schema = Join-Path $repository 'db/init/001_initial_schema.sql'

function Docker {
    param([string[]]$Arguments)
    $output = & docker.exe @Arguments
    if ($LASTEXITCODE -ne 0) { throw "Docker command failed: $($Arguments[0])" }
    return $output
}

function Sql {
    param([string]$Database, [string]$Query)
    return (Docker @('exec', $containerId, 'psql', '-X', '-U', 'postgres', '-d', $Database,
        '-v', 'ON_ERROR_STOP=1', '-At', '-c', $Query)) -join "`n"
}

function Stop-App($app) {
    if (!$app.Process.HasExited) { $app.Process.Kill($true) }
    $app.Process.WaitForExit()
    [IO.File]::WriteAllText($app.Console, $app.Output.GetAwaiter().GetResult() + $app.Error.GetAwaiter().GetResult())
}

function Start-App {
    param([string]$Database, [string]$Label, [switch]$Create, [switch]$ExpectFailure)
    $log = Join-Path $runDirectory "$Label.log"
    $info = [Diagnostics.ProcessStartInfo]::new()
    $info.FileName = Join-Path $JavaHome 'bin/java.exe'
    $info.WorkingDirectory = $repository
    $info.UseShellExecute = $false
    $info.CreateNoWindow = $true
    $info.RedirectStandardOutput = $true
    $info.RedirectStandardError = $true
    # Prevent inherited application/JVM settings from redirecting this disposable run.
    foreach ($key in @($info.Environment.Keys)) {
        if ($key -match '^(SPRING_|DB_|JWT_|POSTGRES_|STUDYMATE_|JAVA_TOOL_OPTIONS$|JDK_JAVA_OPTIONS$|_JAVA_OPTIONS$)') {
            $info.Environment.Remove($key) | Out-Null
        }
    }
    $info.Environment['DB_URL'] = "jdbc:postgresql://127.0.0.1:$dbPort/$Database"
    $info.Environment['DB_USERNAME'] = 'postgres'
    $info.Environment['DB_PASSWORD'] = $password
    $info.Environment['JWT_SECRET'] = $secret
    foreach ($argument in @('-jar', $jar.FullName, '--spring.profiles.active=prod',
            '--spring.config.location=classpath:/application.yaml', '--server.address=127.0.0.1',
            '--server.port=0', '--studymate.meeting.deadlines.enabled=false',
            "--logging.file.name=$log")) { $info.ArgumentList.Add($argument) }
    if ($Create) { $info.ArgumentList.Add('--spring.jpa.hibernate.ddl-auto=create') }
    $process = [Diagnostics.Process]::Start($info)
    $app = [pscustomobject]@{ Process = $process; Output = $process.StandardOutput.ReadToEndAsync();
        Error = $process.StandardError.ReadToEndAsync(); Console = "$log.console.txt"; Log = $log; Url = $null }
    $apps.Add($app)
    for ($i = 0; $i -lt 240; $i++) {
        if ($process.HasExited) {
            Stop-App $app
            $content = Get-Content $log -Raw -ErrorAction SilentlyContinue
            if ($ExpectFailure -and $process.ExitCode -ne 0 -and $content -match 'Schema[ -]validation: missing (table|column)') {
                Write-Host "PASS: $Label rejected incompatible schema"
                return $app
            }
            throw "App exited unexpectedly ($Label). See $log"
        }
        if (Test-Path $log) {
            $content = Get-Content $log -Raw
            if ($content -match 'Started StudymateApplication') {
                if ($ExpectFailure) { throw "Expected schema validation failure: $Label" }
                if ($content -notmatch 'Tomcat started on port (\d+)') { throw 'Could not find HTTP port' }
                $app.Url = "http://127.0.0.1:$($Matches[1])"
                Write-Host "PASS: $Label started with prod profile"
                return $app
            }
        }
        Start-Sleep -Milliseconds 250
    }
    throw "App startup timeout ($Label). See $log"
}

function Api($app, $method, $path, $body, $token, $expected) {
    $parameters = @{ Uri = $app.Url + $path; Method = $method; SkipHttpErrorCheck = $true; TimeoutSec = 15 }
    if ($null -ne $body) { $parameters.Body = $body | ConvertTo-Json -Compress; $parameters.ContentType = 'application/json' }
    if ($token) { $parameters.Headers = @{ Authorization = "Bearer $token" } }
    $response = Invoke-WebRequest @parameters
    if ([int]$response.StatusCode -ne $expected) { throw "Unexpected HTTP status: $method $path -> $($response.StatusCode)" }
    return $response.Content | ConvertFrom-Json
}

Push-Location $repository
try {
    if (!$JavaHome -or !(Test-Path (Join-Path $JavaHome 'bin/java.exe'))) { throw 'Pass a Java 21 home.' }
    $jar = Get-ChildItem build/libs/*.jar | Where-Object Name -NotLike '*-plain.jar' | Select-Object -First 1
    if (!$jar) { throw 'Build the current bootJar first.' }
    Docker @('info', '--format', '{{.ServerVersion}}') | Out-Host
    # Random loopback port; no existing Compose service or persistent volume is used.
    $run = & docker.exe run --detach --name $containerName --label studymate.test=prod-schema --tmpfs /var/lib/postgresql/data -e "POSTGRES_PASSWORD=$password" -e POSTGRES_DB=schema_source -p '127.0.0.1::5432' postgres:16
    $runCode = $LASTEXITCODE
    $owned = & docker.exe inspect --format '{{.Id}} {{index .Config.Labels "studymate.test"}}' $containerName 2>$null
    if ($LASTEXITCODE -eq 0 -and $owned -match '^([a-f0-9]{64}) prod-schema$') { $containerId = $Matches[1] }
    if ($runCode -ne 0 -or !$containerId) { throw 'Could not create owned temporary container.' }
    $mapping = Docker @('port', $containerId, '5432/tcp')
    if ($mapping -notmatch '^127\.0\.0\.1:(\d+)$') { throw 'Unexpected port mapping' }
    $dbPort = $Matches[1]
    $ready = $false
    for ($i = 0; $i -lt 120; $i++) {
        & docker.exe exec $containerId pg_isready -U postgres -d schema_source *> $null
        if ($LASTEXITCODE -eq 0) { $ready = $true; break }
        Start-Sleep -Milliseconds 250
    }
    if (!$ready) { throw 'Temporary PostgreSQL not ready' }
    if ($GenerateSchema) {
        if (Test-Path $schema) { throw 'Initial schema already exists; refusing to overwrite it.' }
        $source = Start-App schema_source generation -Create
        Stop-App $source
        $dump = Docker @('exec', $containerId, 'pg_dump', '-U', 'postgres', '-d', 'schema_source',
            '--schema-only', '--no-owner', '--no-privileges', '--schema=public')
        # pg_dump random restrict markers are psql-specific and not part of the schema.
        $dump = $dump | Where-Object { $_ -notmatch '^\\(un)?restrict ' -and $_ -notmatch '^-- Dumped (from|by)' }
        $dump = $dump -replace '^CREATE SCHEMA public;$', 'CREATE SCHEMA IF NOT EXISTS public;'
        New-Item -ItemType Directory -Path (Split-Path $schema) -Force | Out-Null
        $header = @('-- Initial schema for a NEW, EMPTY PostgreSQL 16 database only.',
            '-- Generated from current JPA mappings; reviewed alongside db/manual history.',
            '-- Apply with psql -X -v ON_ERROR_STOP=1 --single-transaction -f this-file.',
            '-- Do not apply historical db/manual scripts after this baseline.', '')
        [IO.File]::WriteAllLines($schema, [string[]]($header + $dump), [Text.UTF8Encoding]::new($false))
    }
    if (!(Test-Path $schema)) { throw 'Initial schema SQL not found.' }
    Docker @('exec', $containerId, 'createdb', '-U', 'postgres', 'prod_verify') | Out-Null
    Start-App prod_verify empty-schema -ExpectFailure | Out-Null
    Docker @('cp', $schema, "${containerId}:/tmp/initial.sql") | Out-Null
    Docker @('exec', $containerId, 'psql', '-X', '-U', 'postgres', '-d', 'prod_verify',
        '-v', 'ON_ERROR_STOP=1', '--single-transaction', '-f', '/tmp/initial.sql') | Out-Null
    $tables = Sql prod_verify "select count(*) from information_schema.tables where table_schema='public' and table_type='BASE TABLE'"
    Write-Host "PASS: initial SQL applied to empty DB ($tables tables)"
    $app = Start-App prod_verify validated
    $email = 'prod-smoke-' + [guid]::NewGuid().ToString('N') + '@example.com'
    $credentials = @{ email = $email; password = 'Temporary-smoke-password!' }
    $member = Api $app POST /api/members (@{ email = $email; password = $credentials.password; nickname = 'schema test'; activityRegion = 'SEOUL_GANGNAM' }) $null 201
    $login = Api $app POST /api/auth/login $credentials $null 200
    $me = Api $app GET /api/members/me $null $login.accessToken 200
    if ($me.id -ne $member.id) { throw 'Member identity mismatch' }
    Stop-App $app
    $app = Start-App prod_verify restarted
    $login = Api $app POST /api/auth/login $credentials $null 200
    $me = Api $app GET /api/members/me $null $login.accessToken 200
    if ($me.id -ne $member.id) { throw 'Member did not survive restart' }
    if ((Sql prod_verify 'select count(*) from wallet') -ne '1') { throw 'Wallet did not survive restart' }
    Write-Host 'PASS: real HTTP signup/login/me and member/wallet persistence after app restart'
    Stop-App $app
    Sql prod_verify 'ALTER TABLE members DROP COLUMN nickname' | Out-Null
    Start-App prod_verify incompatible-schema -ExpectFailure | Out-Null
    Write-Host "PASS: verification complete. Logs: $runDirectory"
} finally {
    foreach ($app in $apps) { Stop-App $app }
    try {
        if ($containerId) { Docker @('rm', '--force', '--volumes', $containerId) | Out-Host }
    } finally { Pop-Location }
}
