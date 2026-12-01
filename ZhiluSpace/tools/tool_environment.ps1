# Resolve Android tooling without depending on one developer's installation paths.
function Resolve-AndroidTools {
    param([string]$Adb, [string]$Jdk, [switch]$RequireJdk)

    if (-not $Adb) {
        foreach ($sdkRoot in @($env:ANDROID_HOME, $env:ANDROID_SDK_ROOT)) {
            if ($sdkRoot) {
                $candidate = Join-Path $sdkRoot 'platform-tools/adb.exe'
                if (Test-Path -LiteralPath $candidate -PathType Leaf) { $Adb = $candidate; break }
            }
        }
        if (-not $Adb) {
            $command = Get-Command adb -ErrorAction SilentlyContinue
            if ($command) { $Adb = $command.Source }
        }
    }
    if (-not $Adb -or -not (Test-Path -LiteralPath $Adb -PathType Leaf)) {
        throw 'ADB not found. Set ANDROID_HOME, add adb to PATH, or pass -Adb.'
    }
    if (-not $Jdk) { $Jdk = $env:JAVA_HOME }
    if ($RequireJdk -and (-not $Jdk -or -not (Test-Path -LiteralPath (Join-Path $Jdk 'bin/java.exe') -PathType Leaf))) {
        throw 'JDK not found. Set JAVA_HOME to JDK 17, or pass -Jdk.'
    }
    return @{ Adb = $Adb; Jdk = $Jdk }
}
