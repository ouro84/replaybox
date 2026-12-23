<#
.SYNOPSIS
  Builds and publishes a tagged Replaybox release (local CI, see SPEC.md "Releases").

.DESCRIPTION
  1. Reads the version from gradle.properties (replaybox.version=X.Y.Z).
  2. Checks: on main, clean tree, in sync with origin/main, tag vX.Y.Z absent.
  3. Runs testDebugUnitTest assembleDebug assembleRelease (JDK 17) with
     -Preplaybox.signing.required: the build fails if the signing kit is not
     configured, a public release is never signed with the debug key.
  4. Copies the APKs to build/release/replaybox-X.Y.Z-{debug,release}.apk.
  5. Reads each APK's package and version with aapt2 (build-tools 33.0.0):
     package io.github.ouro84.replaybox (com.replaybox with -LegacyPackage),
     versionName X.Y.Z, else it fails.
  6. Verifies both APKs with apksigner (build-tools 33.0.0): v2 and v3
     signatures valid, v3 carrying the rotation lineage debug key -> release key.
  7. Unless -DryRun: tags vX.Y.Z, pushes the tag, creates the GitHub Release
     with both APKs attached (gh CLI, notes generated from merged PRs; with
     -NotesFile, that file's text comes first, then the generated notes).

  From 1.1.2 on, releases ship io.github.ouro84.replaybox (SPEC.md "Transfert
  local"). -LegacyPackage builds com.replaybox instead
  (-Preplaybox.applicationId=com.replaybox): for an emergency patch of the old
  app only. It is still published as the latest release, the only one the old
  app's updater reads, so both apps see it: the new app's updater discards an
  APK whose package is not its own, but a legacy release must be followed right
  away by a new-package release with a higher version.

  Both APKs are signed with the release key and its lineage from the signing
  kit (%USERPROFILE%\.replaybox\signing, scripts/create-signing-key.ps1,
  replaybox.signing.* in %USERPROFILE%\.gradle\gradle.properties): v2 by the
  legacy debug key, v3 by the release key, so v1.0.1 installs update in place.

.EXAMPLE
  powershell -ExecutionPolicy Bypass -File scripts\release.ps1 -DryRun
  powershell -ExecutionPolicy Bypass -File scripts\release.ps1
  powershell -ExecutionPolicy Bypass -File scripts\release.ps1 -NotesFile docs\superpowers\plans\2026-12-17-release-notes-1.1.2.md
#>
param(
    [switch]$DryRun,
    [switch]$LegacyPackage,
    [string]$NotesFile
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot

function Fail([string]$message) {
    Write-Host "release: $message" -ForegroundColor Red
    exit 1
}

# Resolved against the caller's directory, before moving to the repo root. A notes file kept
# untracked inside the repo fails the clean-tree check below: commit it or keep it outside.
if ($NotesFile) {
    if (-not (Test-Path -LiteralPath $NotesFile -PathType Leaf)) { Fail "notes file not found: $NotesFile" }
    $NotesFile = (Resolve-Path -LiteralPath $NotesFile).Path
}

Set-Location $root

if (-not $env:JAVA_HOME) {
    # The JDK 17 the build needs (AGP 8), unpacked in %USERPROFILE%\.jdks.
    $jdk = Get-ChildItem "$env:USERPROFILE\.jdks" -Directory -Filter 'jdk-17*' -ErrorAction SilentlyContinue |
        Sort-Object Name | Select-Object -Last 1
    if (-not $jdk) { Fail 'JDK 17 not found: set JAVA_HOME or unpack one in %USERPROFILE%\.jdks' }
    $env:JAVA_HOME = $jdk.FullName
}

$line = Get-Content (Join-Path $root 'gradle.properties') | Where-Object { $_ -match '^replaybox\.version=' }
if (-not $line) { Fail 'replaybox.version missing from gradle.properties' }
$version = ($line -split '=', 2)[1].Trim()
if ($version -notmatch '^\d+\.\d+\.\d+$') { Fail "replaybox.version '$version' is not X.Y.Z" }
$tag = "v$version"
Write-Host "release: version $version (tag $tag)"

$expectedPackage = if ($LegacyPackage) { 'com.replaybox' } else { 'io.github.ouro84.replaybox' }
Write-Host "release: package $expectedPackage"
if ($LegacyPackage) {
    Write-Host ('release: WARNING -LegacyPackage: this com.replaybox release becomes the latest release for both apps. ' +
        'Publish a new-package (io.github.ouro84.replaybox) release with a higher version right after it.') -ForegroundColor Red
}

if (-not $DryRun) {
    $branch = (git rev-parse --abbrev-ref HEAD).Trim()
    if ($branch -ne 'main') { Fail "must run on main, current branch is $branch" }
    if (git status --porcelain) { Fail 'working tree is not clean' }
    git fetch --quiet origin main --tags
    if ($LASTEXITCODE -ne 0) { Fail 'git fetch failed' }
    if ((git rev-parse HEAD).Trim() -ne (git rev-parse origin/main).Trim()) { Fail 'main is not in sync with origin/main' }
    if (git tag --list $tag) { Fail "tag $tag already exists - bump replaybox.version first" }
}

$gradleArgs = @('--no-daemon', '-Preplaybox.signing.required=true')
if ($LegacyPackage) { $gradleArgs += '-Preplaybox.applicationId=com.replaybox' }
& (Join-Path $root 'gradlew.bat') @gradleArgs testDebugUnitTest assembleDebug assembleRelease
if ($LASTEXITCODE -ne 0) { Fail 'gradle build or tests failed (signing kit missing? run scripts\create-signing-key.ps1)' }

$out = Join-Path $root 'build\release'
New-Item -ItemType Directory -Force $out | Out-Null
$debugApk = Join-Path $out "replaybox-$version-debug.apk"
$releaseApk = Join-Path $out "replaybox-$version-release.apk"
Copy-Item (Join-Path $root 'app\build\outputs\apk\debug\app-debug.apk') $debugApk -Force
Copy-Item (Join-Path $root 'app\build\outputs\apk\release\app-release.apk') $releaseApk -Force
Write-Host "release: built $debugApk"
Write-Host "release: built $releaseApk"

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
$java = Join-Path $env:JAVA_HOME 'bin\java.exe'
$aapt2 = Join-Path $sdk 'build-tools\33.0.0\aapt2.exe'
if (-not (Test-Path $aapt2)) { Fail "aapt2 not found: $aapt2 (install build-tools 33.0.0)" }

foreach ($apk in @($debugApk, $releaseApk)) {
    $badging = @(& $aapt2 dump badging $apk)
    if ($LASTEXITCODE -ne 0 -or $badging.Count -eq 0 -or $badging[0] -notmatch "^package: name='([^']+)'.* versionName='([^']+)'") { Fail "aapt2 could not read the package of $apk" }
    if ($Matches[1] -ne $expectedPackage) { Fail "$apk is package $($Matches[1]), expected $expectedPackage" }
    if ($Matches[2] -ne $version) { Fail "$apk is version $($Matches[2]), expected $version" }
    Write-Host "release: $apk is $expectedPackage $version"
}

foreach ($apk in @($debugApk, $releaseApk)) {
    $verify = (& $java -jar $apksigner verify --verbose --print-certs $apk) -join "`n"
    if ($LASTEXITCODE -ne 0) { Fail "apksigner verify failed on $apk" }
    foreach ($scheme in @('v2 scheme (APK Signature Scheme v2): true', 'v3 scheme (APK Signature Scheme v3): true')) {
        if ($verify -notmatch [regex]::Escape("Verified using $scheme")) { Fail "$apk is not signed with $($scheme -replace ':.*')" }
    }
    $lineage = (& $java -jar $apksigner lineage --in $apk --print-certs) -join "`n"
    if ($LASTEXITCODE -ne 0 -or $lineage -notmatch 'Signer #2 in lineage') { Fail "$apk carries no rotation lineage (debug key -> release key)" }
    Write-Host "release: verified $apk (v2 legacy key, v3 release key with lineage)"
}

if ($DryRun) {
    Write-Host 'release: dry run - no tag, no GitHub Release'
    exit 0
}

git tag -a $tag -m "Replaybox $version"
if ($LASTEXITCODE -ne 0) { Fail 'git tag failed' }
git push origin $tag
if ($LASTEXITCODE -ne 0) { Fail 'git push of the tag failed' }

$notesArgs = @('--generate-notes')
if ($NotesFile) { $notesArgs = @('--notes-file', $NotesFile) + $notesArgs }
gh release create $tag $releaseApk $debugApk --title "Replaybox $version" @notesArgs --latest
if ($LASTEXITCODE -ne 0) { Fail 'gh release create failed (tag is pushed: rerun gh release create by hand)' }
Write-Host "release: published $tag"
