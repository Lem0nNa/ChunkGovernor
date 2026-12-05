# Run the official 1.21.11 Gradle check task. Additional arguments go to Gradle.
$ErrorActionPreference = 'Stop'
Push-Location -LiteralPath $PSScriptRoot
try {
    & (Join-Path $PSScriptRoot 'gradlew.bat') check @args
    $gradleExit = $LASTEXITCODE
} finally {
    Pop-Location
}
exit $gradleExit
