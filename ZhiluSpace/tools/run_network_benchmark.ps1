param(
    [ValidateSet('baseline', 'optimized')][string]$Variant = 'optimized',
    [string]$Serial = '',
    [int]$Rounds = 3,
    [int]$Iterations = 20,
    [int]$Warmups = 2,
    [string]$Delays = '0,300',
    [string]$RunId = ('network-' + (Get-Date -Format 'yyyyMMdd-HHmmss')),
    [string]$OutputRoot = '',
    [string]$Adb = '',
    [string]$Jdk = '',
    [switch]$Offline,
    [switch]$SkipBuild,
    [switch]$SkipInstall
)
$ErrorActionPreference = 'Stop'
if ($RunId -notmatch '^[A-Za-z0-9_-]+$') { throw 'Invalid run ID' }
$projectRoot = Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot 'tool_environment.ps1')
$androidTools = Resolve-AndroidTools -Adb $Adb -Jdk $Jdk -RequireJdk:(-not $SkipBuild)
$Adb = $androidTools.Adb
$Jdk = $androidTools.Jdk
if (-not $Serial) {
    $available = @(& $Adb devices | Select-String '^([^\s]+)\s+device$' | ForEach-Object { $_.Matches[0].Groups[1].Value })
    if ($available.Count -ne 1) { throw 'Connect one device, or specify -Serial explicitly.' }
    $Serial = $available[0]
}
if (-not $OutputRoot) { $OutputRoot = Join-Path (Split-Path -Parent $projectRoot) 'benchmark-results/network' }
$destination = Join-Path $OutputRoot $RunId
if (Test-Path -LiteralPath $destination) { throw "Output exists: $destination" }
New-Item -ItemType Directory -Path $destination -Force | Out-Null
function Invoke-Checked([string]$Executable, [string[]]$Arguments) {
    & $Executable @Arguments
    if ($LASTEXITCODE -ne 0) { throw "Command failed: $Executable $Arguments" }
}
Push-Location $projectRoot
try {
    if (-not $SkipBuild) {
        $env:JAVA_HOME = $Jdk
        $buildArguments = @(':app:assembleBenchmark', ':app:assembleBenchmarkAndroidTest')
        if ($Offline) { $buildArguments += '--offline' }
        & .\gradlew.bat @buildArguments *> (Join-Path $destination 'build.log')
        if ($LASTEXITCODE -ne 0) {
            Get-Content -LiteralPath (Join-Path $destination 'build.log') -Tail 55
            throw 'Build failed'
        }
    }
    $hashes = @()
    $sourcePaths = @(Get-ChildItem -Path 'app/src/main','app/src/benchmark','app/src/androidTest','app/src/test' -Recurse -File -Filter '*.kt' |
        ForEach-Object { $_.FullName.Substring($projectRoot.Length + 1) }) +
        @('app/build.gradle.kts', 'gradle/libs.versions.toml', 'tools/run_network_benchmark.ps1', 'tools/network_benchmark_report.py', 'tools/tool_environment.ps1')
    foreach ($path in ($sourcePaths | Sort-Object)) {
        $hashes += [pscustomobject]@{ path = $path.Replace('\','/'); sha256 = (Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash.ToLowerInvariant() }
    }
    $hashes | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $destination 'source_hashes.json') -Encoding UTF8
    $qemu = (& $Adb -s $Serial shell getprop ro.kernel.qemu) -join ''
    $environment = if ($Serial.StartsWith('emulator-') -or $qemu.Trim() -eq '1') { 'emulator' } else { 'physical_unverified' }
    [pscustomobject]@{ variant=$Variant; serial=$Serial; environment=$environment; rounds=$Rounds;
        iterations=$Iterations; warmups=$Warmups; delays=$Delays; runId=$RunId; skipBuild=[bool]$SkipBuild } |
        ConvertTo-Json | Set-Content -LiteralPath (Join-Path $destination 'host_run.json') -Encoding UTF8
    $packages = @(
        @{ package='com.zhilu.space.benchmark'; file='app/build/outputs/apk/benchmark/app-benchmark.apk'; copy='app-benchmark.apk' },
        @{ package='com.zhilu.space.benchmark.test'; file='app/build/outputs/apk/androidTest/benchmark/app-benchmark-androidTest.apk'; copy='app-benchmark-androidTest.apk' }
    )
    $apkHashes = @()
    foreach ($item in $packages) {
        if (-not $SkipInstall) { Invoke-Checked $Adb @('-s',$Serial,'install','-r',$item.file) }
        $remoteApk = ((& $Adb -s $Serial shell pm path $item.package) |
            Where-Object { $_ -like 'package:*/base.apk' } | Select-Object -First 1) -replace '^package:', ''
        if ($remoteApk -notmatch '^/data/app/[A-Za-z0-9_~=/+.-]+\.apk$') { throw 'Cannot locate installed APK' }
        $remoteOutput = & $Adb -s $Serial shell sha256sum $remoteApk
        if ($LASTEXITCODE -ne 0) { throw 'Cannot hash installed APK' }
        $remoteHash = (($remoteOutput -join '').Trim() -split '\s+')[0]
        $localHash = (Get-FileHash -LiteralPath $item.file -Algorithm SHA256).Hash.ToLowerInvariant()
        if ($localHash -ne $remoteHash) { throw "Installed APK mismatch: $($item.package)" }
        Copy-Item -LiteralPath $item.file -Destination (Join-Path $destination $item.copy)
        $apkHashes += [pscustomobject]@{ package=$item.package; localSha256=$localHash; installedSha256=$remoteHash; matches=$true }
    }
    $apkHashes | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $destination 'apk_hashes.json') -Encoding UTF8
    Invoke-Checked $Adb @('-s',$Serial,'shell','input','keyevent','KEYCODE_WAKEUP')
    Invoke-Checked $Adb @('-s',$Serial,'shell','wm','dismiss-keyguard')
    $instrumentArguments = @('-s',$Serial,'shell','am','instrument','-w','-r','-e','class',
        'com.zhilu.space.network.NetworkLoadingBenchmarkTest','-e','variant',$Variant,'-e','rounds',"$Rounds",
        '-e','iterations',"$Iterations",'-e','warmups',"$Warmups",'-e','delays',$Delays,
        '-e','runId',$RunId,'-e','environment',$environment,
        'com.zhilu.space.benchmark.test/androidx.test.runner.AndroidJUnitRunner')
    Write-Host "Running ${Variant}: $RunId ($environment)."
    $result = & $Adb @instrumentArguments 2>&1
    $instrumentExit = $LASTEXITCODE
    $result | Set-Content -LiteralPath (Join-Path $destination 'instrumentation.txt') -Encoding UTF8
    $result | Write-Host
    if ($instrumentExit -ne 0 -or ($result -join "`n") -notmatch 'OK \(1 test\)') { throw 'Instrumentation failed' }
    $raw = Join-Path $destination 'raw'
    New-Item -ItemType Directory -Path $raw | Out-Null
    Push-Location $raw
    try {
        foreach ($name in @('metadata.json','samples.csv','http.csv')) {
            Invoke-Checked $Adb @('-s',$Serial,'pull',"/sdcard/Android/data/com.zhilu.space.benchmark/files/network-benchmark/$RunId/$name",$name)
        }
    } finally { Pop-Location }
    Invoke-Checked 'python' @((Join-Path $PSScriptRoot 'network_benchmark_report.py'), $raw)
    Write-Host "Saved: $destination"
} finally { Pop-Location }
