<#
.SYNOPSIS
  Creates the Replaybox signing kit (release key + rotation lineage), once per owner.

.DESCRIPTION
  Run it yourself, in your own PowerShell window: it prompts for a password.
  1. Refuses to run if the kit folder already holds a kit file (never overwrites a key).
  2. Generates the release key: replaybox-release.jks, RSA 4096, alias replaybox.
  3. Copies ~/.android/debug.keystore to debug-legacy.keystore (alias androiddebugkey):
     every build up to v1.0.1 is signed with it, and devices on API 26-27 keep
     verifying v2 signatures with it, so it is kept forever.
  4. Creates replaybox.lineage with apksigner rotate (debug key -> release key).
  5. Appends the replaybox.signing.* properties to the Gradle user gradle.properties,
     only if none is there yet. From then on every build of this machine signs
     with the release key and its lineage (app/build.gradle.kts, SPEC.md "Releases").

  Losing the kit makes every later update impossible without uninstalling: back
  the folder up, encrypted, off this machine.

.PARAMETER SigningDir
  Kit folder. Default: %USERPROFILE%\.replaybox\signing.

.PARAMETER GradleProperties
  Gradle properties file to append to. Default: gradle.properties of the Gradle
  user home (%GRADLE_USER_HOME%, else %USERPROFILE%\.gradle).

.EXAMPLE
  powershell -ExecutionPolicy Bypass -File scripts\create-signing-key.ps1
#>
param(
    [string]$SigningDir = (Join-Path $env:USERPROFILE '.replaybox\signing'),
    [string]$GradleProperties
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot

function Fail([string]$message) {
    Write-Host "create-signing-key: $message" -ForegroundColor Red
    exit 1
}

if (-not $GradleProperties) {
    $gradleHome = if ($env:GRADLE_USER_HOME) { $env:GRADLE_USER_HOME } else { Join-Path $env:USERPROFILE '.gradle' }
    $GradleProperties = Join-Path $gradleHome 'gradle.properties'
}
if (-not $env:JAVA_HOME) {
    # The JDK 17 the build needs (AGP 8), unpacked in %USERPROFILE%\.jdks.
    $jdk = Get-ChildItem "$env:USERPROFILE\.jdks" -Directory -Filter 'jdk-17*' -ErrorAction SilentlyContinue |
        Sort-Object Name | Select-Object -Last 1
    if (-not $jdk) { Fail 'JDK 17 not found: set JAVA_HOME or unpack one in %USERPROFILE%\.jdks' }
    $env:JAVA_HOME = $jdk.FullName
}
$keytool = Join-Path $env:JAVA_HOME 'bin\keytool.exe'
$java = Join-Path $env:JAVA_HOME 'bin\java.exe'
if (-not (Test-Path $keytool)) { Fail "keytool not found in JAVA_HOME ($env:JAVA_HOME)" }

# Same SDK as the build: local.properties sdk.dir, else ANDROID_HOME, else the default.
$sdk = $null
$localProperties = Join-Path $root 'local.properties'
if (Test-Path $localProperties) {
    $sdkLine = Get-Content $localProperties | Where-Object { $_ -match '^sdk\.dir=' }
    if ($sdkLine) { $sdk = (($sdkLine -split '=', 2)[1] -replace '\\:', ':' -replace '\\\\', '\').Trim() }
}
if (-not $sdk) { $sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { Join-Path $env:LOCALAPPDATA 'Android\Sdk' } }
$apksigner = Join-Path $sdk 'build-tools\33.0.0\lib\apksigner.jar'
if (-not (Test-Path $apksigner)) { Fail "apksigner not found: $apksigner (install build-tools 33.0.0)" }

$debugKeystore = Join-Path $env:USERPROFILE '.android\debug.keystore'
if (-not (Test-Path $debugKeystore)) { Fail "debug keystore not found: $debugKeystore (the key every installed build is signed with)" }

$releaseKeystore = Join-Path $SigningDir 'replaybox-release.jks'
$legacyKeystore = Join-Path $SigningDir 'debug-legacy.keystore'
$lineage = Join-Path $SigningDir 'replaybox.lineage'
foreach ($existing in @($releaseKeystore, $legacyKeystore, $lineage)) {
    if (Test-Path $existing) { Fail "$existing already exists: a signing kit is already there, nothing is overwritten" }
}

$propertiesPresent = (Test-Path $GradleProperties) -and
    (Select-String -Path $GradleProperties -Pattern '^\s*replaybox\.signing\.' -Quiet)

function Read-Password([string]$prompt) {
    $secure = Read-Host -Prompt $prompt -AsSecureString
    $bstr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure)
    try { return [Runtime.InteropServices.Marshal]::PtrToStringBSTR($bstr) }
    finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr) }
}

Write-Host "create-signing-key: new kit in $SigningDir"
$password = Read-Password 'Password of the new release key (12+ characters)'
# Printable ASCII without backslash: gradle.properties is read as ISO-8859-1 with \ escapes.
if ($password.Length -lt 12) { Fail 'password too short (12 characters at least)' }
if ($password -notmatch '^[\x20-\x5B\x5D-\x7E]+$') { Fail 'password must be printable ASCII without backslash' }
if ($password -cne (Read-Password 'Same password again')) { Fail 'passwords differ' }

# Passwords reach keytool and apksigner through the environment, never their command line.
$env:REPLAYBOX_RELEASE_PASSWORD = $password
$env:REPLAYBOX_LEGACY_PASSWORD = 'android' # Android SDK debug keystore password
try {
    & $keytool -list -keystore $debugKeystore -storepass:env REPLAYBOX_LEGACY_PASSWORD -alias androiddebugkey | Out-Null
    if ($LASTEXITCODE -ne 0) { Fail "$debugKeystore does not open with the standard debug password or has no androiddebugkey" }

    New-Item -ItemType Directory -Force $SigningDir | Out-Null
    & $keytool -genkeypair -keystore $releaseKeystore -storetype PKCS12 -alias replaybox `
        -keyalg RSA -keysize 4096 -validity 18250 -dname 'CN=Replaybox' `
        -storepass:env REPLAYBOX_RELEASE_PASSWORD -keypass:env REPLAYBOX_RELEASE_PASSWORD
    if ($LASTEXITCODE -ne 0) { Fail "keytool -genkeypair failed: delete the partial kit in $SigningDir and rerun" }

    Copy-Item $debugKeystore $legacyKeystore

    & $java -jar $apksigner rotate --out $lineage `
        --old-signer --ks $legacyKeystore --ks-key-alias androiddebugkey --ks-pass env:REPLAYBOX_LEGACY_PASSWORD `
        --new-signer --ks $releaseKeystore --ks-key-alias replaybox --ks-pass env:REPLAYBOX_RELEASE_PASSWORD
    if ($LASTEXITCODE -ne 0) { Fail "apksigner rotate failed: delete the partial kit in $SigningDir and rerun" }
    & $java -jar $apksigner lineage --in $lineage --print-certs
    if ($LASTEXITCODE -ne 0) { Fail "apksigner lineage check failed: delete the partial kit in $SigningDir and rerun" }
}
finally {
    Remove-Item Env:REPLAYBOX_RELEASE_PASSWORD, Env:REPLAYBOX_LEGACY_PASSWORD -ErrorAction SilentlyContinue
}

if ($propertiesPresent) {
    Write-Host "create-signing-key: $GradleProperties already has replaybox.signing.* properties: left untouched, check they point to $SigningDir" -ForegroundColor Yellow
} else {
    $slash = { param($path) $path -replace '\\', '/' }
    $lines = @(
        '',
        '# Replaybox signing kit (scripts/create-signing-key.ps1). Never commit these lines.',
        "replaybox.signing.legacyKeystore=$(& $slash $legacyKeystore)",
        'replaybox.signing.legacyPassword=android',
        "replaybox.signing.releaseKeystore=$(& $slash $releaseKeystore)",
        "replaybox.signing.releasePassword=$password",
        "replaybox.signing.lineage=$(& $slash $lineage)"
    )
    New-Item -ItemType Directory -Force (Split-Path -Parent $GradleProperties) | Out-Null
    Add-Content -Path $GradleProperties -Value $lines -Encoding ASCII
    Write-Host "create-signing-key: replaybox.signing.* properties appended to $GradleProperties"
}

Write-Host ''
Write-Host 'create-signing-key: kit ready. Every build of this machine now signs with the release key.'
Write-Host "BACK UP $SigningDir NOW, encrypted, off this machine (and the password)." -ForegroundColor Yellow
Write-Host 'Losing it makes every later update impossible without uninstalling the app.' -ForegroundColor Yellow
