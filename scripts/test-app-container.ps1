param([string]$Image = 'studymate:local')

# PowerShell 7. Uses an existing image; never builds, pushes or accesses Compose.
$ErrorActionPreference = 'Stop'
$repository = Split-Path -Parent $PSScriptRoot
$run = 'studymate-app-test-' + [guid]::NewGuid().ToString('N').Substring(0, 12)
$logDirectory = Join-Path $repository "build/container-test/$run"
New-Item -ItemType Directory -Path $logDirectory -Force | Out-Null
$owned = [System.Collections.Generic.List[string]]::new()
$network = $null
$password = [guid]::NewGuid().ToString('N')
$secret = [guid]::NewGuid().ToString('N') + [guid]::NewGuid().ToString('N')

function Invoke-Docker([string[]]$Arguments) {
    $output = & docker.exe @Arguments
    if ($LASTEXITCODE -ne 0) { throw "Docker operation failed: $($Arguments[0])" }
    return $output
}

function New-OwnedContainer([string]$Name, [string[]]$Arguments) {
    # Create separately so ownership is recorded even when start/port binding fails.
    $id = Invoke-Docker (@('create', '--name', $Name, '--label', "studymate.test=$run") + $Arguments)
    $owned.Add($id)
    Invoke-Docker @('start', $id) | Out-Null
    return $id
}

function Sql([string]$Query) {
    return (Invoke-Docker @('exec', $db, 'psql', '-X', '-U', 'postgres', '-d', 'container_test',
        '-v', 'ON_ERROR_STOP=1', '-At', '-c', $Query)) -join "`n"
}

function Start-App([string]$Suffix) {
    $id = New-OwnedContainer "$run-$Suffix" @('--network', $network, '-p', '127.0.0.1::8080',
        '-e', 'SPRING_PROFILES_ACTIVE=prod', '-e', 'DB_URL=jdbc:postgresql://test-db:5432/container_test',
        '-e', 'DB_USERNAME=postgres', '-e', "DB_PASSWORD=$password", '-e', "JWT_SECRET=$secret",
        '-e', 'STUDYMATE_MEETING_DEADLINES_ENABLED=false', $imageId)
    for ($i = 0; $i -lt 120; $i++) {
        $logs = (& docker.exe logs $id 2>&1 | Out-String)
        if ($logs -match 'Started StudymateApplication') {
            if ($logs -notmatch 'profile is active: "prod"') { throw 'prod profile not active' }
            $mapping = Invoke-Docker @('port', $id, '8080/tcp')
            if ($mapping -notmatch '^127\.0\.0\.1:(\d+)$') { throw 'Unexpected HTTP binding' }
            $url = "http://127.0.0.1:$($Matches[1])"
            $uid = Invoke-Docker @('exec', $id, 'id', '-u')
            if ($uid -eq '0') { throw 'App is running as root' }
            Write-Host "PASS: $Suffix prod startup, non-root UID $uid"
            return [pscustomobject]@{ Id = $id; Url = $url }
        }
        if ((Invoke-Docker @('inspect', '--format', '{{.State.Running}}', $id)) -ne 'true') {
            throw "App exited before startup; logs will be saved in $logDirectory"
        }
        Start-Sleep -Milliseconds 500
    }
    throw 'App startup timeout'
}

function Api($app, $method, $path, $body, $token, $expected) {
    $parameters = @{ Uri = $app.Url + $path; Method = $method; SkipHttpErrorCheck = $true; TimeoutSec = 15 }
    if ($null -ne $body) { $parameters.Body = $body | ConvertTo-Json -Compress; $parameters.ContentType = 'application/json' }
    if ($token) { $parameters.Headers = @{ Authorization = "Bearer $token" } }
    $response = Invoke-WebRequest @parameters
    if ([int]$response.StatusCode -ne $expected) { throw "HTTP $method $path expected $expected, got $($response.StatusCode)" }
    Write-Host "PASS: $method $path -> $expected"
    return $response.Content | ConvertFrom-Json
}

try {
    $imageId = Invoke-Docker @('image', 'inspect', '--format', '{{.Id}}', $Image)
    Write-Host "Testing existing image: $imageId"
    $network = Invoke-Docker @('network', 'create', '--label', "studymate.test=$run", "$run-network")
    $db = New-OwnedContainer "$run-db" @('--network', $network, '--network-alias', 'test-db',
        '--tmpfs', '/var/lib/postgresql/data', '-e', 'POSTGRES_DB=container_test',
        '-e', "POSTGRES_PASSWORD=$password", 'postgres:16')
    $ready = $false
    for ($i = 0; $i -lt 120; $i++) {
        & docker.exe exec $db pg_isready -U postgres -d container_test *> $null
        if ($LASTEXITCODE -eq 0) { $ready = $true; break }
        Start-Sleep -Milliseconds 500
    }
    if (!$ready) { throw 'Temporary DB startup timeout' }
    Invoke-Docker @('cp', (Join-Path $repository 'db/init/001_initial_schema.sql'), "${db}:/tmp/initial.sql") | Out-Null
    Invoke-Docker @('exec', $db, 'psql', '-X', '-U', 'postgres', '-d', 'container_test',
        '-v', 'ON_ERROR_STOP=1', '--single-transaction', '-f', '/tmp/initial.sql') | Out-Null
    Write-Host 'PASS: initial schema applied to isolated PostgreSQL (no host DB port)'
    $schemaBefore = Sql "select md5(string_agg(table_name || ':' || column_name || ':' || data_type, ',' order by table_name, ordinal_position)) from information_schema.columns where table_schema='public'"
    $first = Start-App 'first'
    $email = [guid]::NewGuid().ToString('N') + '@example.com'
    $credentials = @{ email = $email; password = 'Container-test-password!' }
    $member = Api $first POST /api/members (@{ email = $email; password = $credentials.password;
        nickname = 'container test'; activityRegion = 'SEOUL_GANGNAM' }) $null 201
    $login = Api $first POST /api/auth/login $credentials $null 200
    $me = Api $first GET /api/members/me $null $login.accessToken 200
    if ($me.id -ne $member.id) { throw 'Member identity mismatch' }
    $before = Sql "select row_to_json(m)::text from members m order by id"
    $walletBefore = Sql "select row_to_json(w)::text from wallet w order by id"
    if ((Sql 'select count(*) from members') -ne '1' -or (Sql 'select count(*) from wallet') -ne '1') {
        throw 'Expected exactly one persisted member and wallet'
    }
    Invoke-Docker @('stop', '--time', '20', $first.Id) | Out-Null
    (& docker.exe logs $first.Id 2>&1 | Out-String) | Set-Content (Join-Path $logDirectory 'first.log')
    Invoke-Docker @('rm', '--volumes', $first.Id) | Out-Null
    $owned.Remove($first.Id) | Out-Null
    $second = Start-App 'recreated'
    if ($first.Id -eq $second.Id) { throw 'Expected a new container ID' }
    $login = Api $second POST /api/auth/login $credentials $null 200
    $me = Api $second GET /api/members/me $null $login.accessToken 200
    if ($me.id -ne $member.id) { throw 'Member identity changed after recreation' }
    if ($before -ne (Sql "select row_to_json(m)::text from members m order by id")) { throw 'Member row changed' }
    if ($walletBefore -ne (Sql "select row_to_json(w)::text from wallet w order by id")) { throw 'Wallet row changed' }
    $schemaAfter = Sql "select md5(string_agg(table_name || ':' || column_name || ':' || data_type, ',' order by table_name, ordinal_position)) from information_schema.columns where table_schema='public'"
    if ($schemaBefore -ne $schemaAfter) { throw 'Schema columns changed during app startup' }
    $report = [ordered]@{ image = $imageId; profile = 'prod'; database = 'container_test';
        firstContainer = $first.Id; recreatedContainer = $second.Id; memberId = $member.id;
        memberRowPreserved = $true; walletRowPreserved = $true; schemaColumnsPreserved = $true }
    $report | ConvertTo-Json | Set-Content (Join-Path $logDirectory 'result.json')
    Write-Host "PASS: app container removed/recreated; identical member and wallet rows preserved. Report: $logDirectory"
} finally {
    $cleanupFailed = $false
    foreach ($id in $owned) {
        (& docker.exe logs $id 2>&1 | Out-String) | Set-Content (Join-Path $logDirectory "$id.log")
        & docker.exe rm --force --volumes $id | Out-Host
        if ($LASTEXITCODE -ne 0) { $cleanupFailed = $true }
    }
    if ($network) {
        & docker.exe network rm $network | Out-Host
        if ($LASTEXITCODE -ne 0) { $cleanupFailed = $true }
    }
    if ($cleanupFailed) { throw "Temporary resource cleanup failed for $run" }
}
