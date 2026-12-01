param(
    [ValidateSet('search', 'study')][string]$Benchmark = 'search',
    [string]$Serial = '',
    [string]$Sizes = '10000,100000',
    [int]$Iterations = 200,
    [int]$Warmups = 20,
    [int]$Seed = 20261130,
    [int]$Rounds = 3,
    [string]$RunId = ('run-' + (Get-Date -Format 'yyyyMMdd-HHmmss') + '-' + [guid]::NewGuid().ToString('N').Substring(0, 6)),
    [string]$Adb = '',
    [string]$Jdk = '',
    [string]$OutputRoot = '',
    [switch]$SkipBuild,
    [switch]$SkipInstall,
    [switch]$Offline
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot 'tool_environment.ps1')
$androidTools = Resolve-AndroidTools -Adb $Adb -Jdk $Jdk -RequireJdk:(-not $SkipBuild)
$Adb = $androidTools.Adb
$Jdk = $androidTools.Jdk
if ($RunId -notmatch '^[A-Za-z0-9_-]+$') { throw 'RunId must contain only ASCII letters, numbers, underscores and hyphens.' }
if ($Sizes -notmatch '^\d+(,\d+)*$') { throw 'Sizes must be comma-separated integers.' }
if ($Iterations -lt 1 -or $Iterations -gt 2000 -or $Warmups -lt 0 -or $Warmups -gt 200) { throw 'Invalid iteration/warmup count.' }
if (-not $Serial) {
    $available = @(& $Adb devices | Select-String '^([^\s]+)\s+device$' | ForEach-Object { $_.Matches[0].Groups[1].Value })
    if ($available.Count -ne 1) { throw 'Connect one device, or specify -Serial explicitly.' }
    $Serial = $available[0]
}
$state = & $Adb -s $Serial get-state 2>&1
if ($LASTEXITCODE -ne 0 -or ($state -join '').Trim() -ne 'device') { throw "Device unavailable: $Serial" }
$qemu = (& $Adb -s $Serial shell getprop ro.kernel.qemu) -join ''
$hardware = ((& $Adb -s $Serial shell getprop ro.hardware) -join '').Trim()
$environment = if ($Serial.StartsWith('emulator-') -or $qemu.Trim() -eq '1' -or $hardware -match 'ranchu|goldfish|vbox|qemu') { 'emulator' } else { 'physical_unverified' }
if ($Rounds -lt 1 -or $Rounds -gt 10) { throw 'Rounds must be between 1 and 10.' }
$testClass = if ($Benchmark -eq 'study') { 'com.zhilu.space.study.StudyWriteBenchmarkTest' } else { 'com.zhilu.space.search.SearchBenchmarkTest' }
$remoteDirectory = if ($Benchmark -eq 'study') { 'study-benchmark' } else { 'search-benchmark' }
$reportScript = if ($Benchmark -eq 'study') { 'tools/study_benchmark_report.py' } else { 'tools/search_benchmark_report.py' }
$reportFiles = if ($Benchmark -eq 'study') { @('metadata.json', 'samples.csv', 'transactions.csv') } else { @('metadata.json', 'samples.csv') }
if (-not $OutputRoot) {
    $OutputRoot = Join-Path (Split-Path -Parent $projectRoot) "benchmark-results/$Benchmark"
}
$destination = [System.IO.Path]::GetFullPath((Join-Path $OutputRoot $RunId))
if (Test-Path -LiteralPath $destination) { throw "Output directory already exists: $destination" }
[System.IO.Directory]::CreateDirectory($destination) | Out-Null

function Invoke-Checked([string]$Program, [string[]]$Arguments) {
    & $Program @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Program failed with exit code $LASTEXITCODE" }
}

Push-Location $projectRoot
try {
    if (-not $SkipBuild) {
        $env:JAVA_HOME = $Jdk
        $gradleArguments = @(':app:assembleBenchmark', ':app:assembleBenchmarkAndroidTest', '--console=plain')
        if ($Offline) { $gradleArguments += '--offline' }
        Invoke-Checked '.\gradlew.bat' $gradleArguments
    }
    $sourcePaths = @(
        'app/build.gradle.kts', 'gradle/libs.versions.toml',
        'app/src/main/java/com/zhilu/space/data/local/FtsSchema.kt',
        'app/src/main/java/com/zhilu/space/data/local/dao/ContentDaos.kt',
        'app/src/main/java/com/zhilu/space/data/repository/SearchRepository.kt',
        'app/src/main/java/com/zhilu/space/util/CjkTokenizer.kt',
        'app/src/benchmark/java/com/zhilu/space/benchmark/SearchBenchmarkDatabase.kt',
        'app/src/benchmark/java/com/zhilu/space/benchmark/SearchBenchmarkActivity.kt',
        'app/src/benchmark/AndroidManifest.xml',
        'app/src/androidTest/java/com/zhilu/space/search/SearchBenchmarkTest.kt',
        'tools/run_search_benchmark.ps1', 'tools/search_benchmark_report.py', 'tools/tool_environment.ps1'
    )
    if ($Benchmark -eq 'study') {
        $sourcePaths += @(
            'app/src/main/java/com/zhilu/space/study/StudyTimeTracker.kt',
            'app/src/main/java/com/zhilu/space/study/StudyTimeRules.kt',
            'app/src/main/java/com/zhilu/space/data/repository/StudyRepository.kt',
            'app/src/main/java/com/zhilu/space/data/local/dao/TaskDaos.kt',
            'app/src/main/java/com/zhilu/space/data/local/entity/Entities.kt',
            'app/src/benchmark/java/com/zhilu/space/benchmark/StudyBenchmarkDatabase.kt',
            'app/src/androidTest/java/com/zhilu/space/study/StudyWriteBenchmarkTest.kt',
            'tools/run_study_benchmark.ps1', 'tools/study_benchmark_report.py'
        )
    }
    $hashes = $sourcePaths | ForEach-Object {
        [pscustomobject]@{ path = $_; sha256 = (Get-FileHash -LiteralPath $_ -Algorithm SHA256).Hash.ToLowerInvariant() }
    }
    $hashes | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $destination 'source_hashes.json') -Encoding UTF8
    @('app/build/outputs/apk/benchmark/app-benchmark.apk',
      'app/build/outputs/apk/androidTest/benchmark/app-benchmark-androidTest.apk') | ForEach-Object {
        [pscustomobject]@{ path = $_; sha256 = (Get-FileHash -LiteralPath $_ -Algorithm SHA256).Hash.ToLowerInvariant() }
    } | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $destination 'apk_hashes.json') -Encoding UTF8
    [pscustomobject]@{ serial = $Serial; environment = $environment; hardware = $hardware; qemu = $qemu.Trim();
        benchmark = $Benchmark; rounds = $Rounds; sizes = $Sizes; iterations = $Iterations; warmups = $Warmups; seed = $Seed; runId = $RunId; skipInstall = [bool]$SkipInstall } |
        ConvertTo-Json | Set-Content -LiteralPath (Join-Path $destination 'host_run.json') -Encoding UTF8
    $packages = @(
        @{ package = 'com.zhilu.space.benchmark'; path = 'app/build/outputs/apk/benchmark/app-benchmark.apk' },
        @{ package = 'com.zhilu.space.benchmark.test'; path = 'app/build/outputs/apk/androidTest/benchmark/app-benchmark-androidTest.apk' }
    )
    if (-not $SkipInstall) {
        foreach ($item in $packages) { Invoke-Checked $Adb @('-s', $Serial, 'install', '-r', $item.path) }
    }
    $installedHashes = foreach ($item in $packages) {
        $remoteApk = ((& $Adb -s $Serial shell pm path $item.package) |
            Where-Object { $_ -like 'package:*/base.apk' } | Select-Object -First 1) -replace '^package:', ''
        if ($remoteApk -notmatch '^/data/app/[A-Za-z0-9_~=/+.-]+\.apk$') { throw "Installed APK unavailable: $($item.package)" }
        $remoteHashOutput = & $Adb -s $Serial shell sha256sum $remoteApk
        if ($LASTEXITCODE -ne 0) { throw "Cannot verify installed APK: $($item.package)" }
        $remoteHash = (($remoteHashOutput -join '').Trim() -split '\s+')[0]
        $localHash = (Get-FileHash -LiteralPath $item.path -Algorithm SHA256).Hash.ToLowerInvariant()
        if ($remoteHash -ne $localHash) { throw "Installed APK differs from local build: $($item.package). Run again without -SkipInstall." }
        [pscustomobject]@{ package = $item.package; sha256 = $remoteHash; matchesLocal = $true }
    }
    $installedHashes | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $destination 'installed_apk_hashes.json') -Encoding UTF8
    Write-Host "Running $Benchmark benchmark $RunId on $Serial ($environment)."
    $instrumentArguments = @('-s', $Serial, 'shell', 'am', 'instrument', '-w', '-r',
        '-e', 'class', $testClass,
        '-e', 'sizes', $Sizes, '-e', 'iterations', "$Iterations", '-e', 'warmups', "$Warmups",
        '-e', 'seed', "$Seed", '-e', 'runId', $RunId, '-e', 'environment', $environment,
        '-e', 'rounds', "$Rounds",
        'com.zhilu.space.benchmark.test/androidx.test.runner.AndroidJUnitRunner')
    $instrumentOutput = & $Adb @instrumentArguments 2>&1
    $instrumentExitCode = $LASTEXITCODE
    $instrumentOutput | Set-Content -LiteralPath (Join-Path $destination 'instrumentation.txt') -Encoding UTF8
    $instrumentOutput | Write-Host
    if ($instrumentExitCode -ne 0 -or ($instrumentOutput -join "`n") -notmatch 'OK \(1 test\)') {
        throw "Instrumentation failed. See $destination\instrumentation.txt"
    }
    # 部分 Windows ADB 不能创建含中文的绝对目标路径，先由 PowerShell 建目录，再使用相对文件名。
    $rawDirectory = Join-Path $destination 'raw'
    [System.IO.Directory]::CreateDirectory($rawDirectory) | Out-Null
    Push-Location $rawDirectory
    try {
        foreach ($file in $reportFiles) {
            Invoke-Checked $Adb @('-s', $Serial, 'pull', "/sdcard/Android/data/com.zhilu.space.benchmark/files/$remoteDirectory/$RunId/$file", $file)
        }
    } finally {
        Pop-Location
    }
    Invoke-Checked 'python' @($reportScript, (Join-Path $destination 'raw'))
    Write-Host "Reports saved to $destination"
} finally {
    Pop-Location
}
