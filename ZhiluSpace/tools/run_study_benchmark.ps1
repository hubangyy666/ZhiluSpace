param(
    [string]$Serial = '',
    [int]$Rounds = 3,
    [string]$RunId = ('study-' + (Get-Date -Format 'yyyyMMdd-HHmmss') + '-' + [guid]::NewGuid().ToString('N').Substring(0, 6)),
    [string]$Adb = '',
    [string]$Jdk = '',
    [string]$OutputRoot = '',
    [switch]$SkipBuild,
    [switch]$SkipInstall,
    [switch]$Offline
)

$parameters = @{
    Benchmark = 'study'; Serial = $Serial; Rounds = $Rounds; RunId = $RunId
    Adb = $Adb; Jdk = $Jdk; OutputRoot = $OutputRoot
    SkipBuild = $SkipBuild; SkipInstall = $SkipInstall; Offline = $Offline
}
& (Join-Path $PSScriptRoot 'run_search_benchmark.ps1') @parameters
