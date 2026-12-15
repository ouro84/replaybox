<#
.SYNOPSIS
  Builds and publishes a tagged Replaybox release (local CI, see SPEC.md "Releases").

.DESCRIPTION
  1. Reads the version from gradle.properties (replaybox.version=X.Y.Z).
  2. Checks: on main, clean tree, in sync with origin/main, tag vX.Y.Z absent.
  3. Runs testDebugUnitTest assembleDebug assembleRelease (JDK 11) with
     -Preplaybox.signing.required: the build fails if the signing kit is not
     configured, a public release is never signed with the debug key.
  4. Copies the APKs to build/release/replaybox-X.Y.Z-{debug,release}.apk.
  5. Verifies both APKs with apksigner (build-tools 33.0.0): v2 and v3
     signatures valid, v3 carrying the rotation lineage debug key -> release key.
  6. Unless -DryRun: tags vX.Y.Z, pushes the tag, creates the GitHub Release
     with both APKs attached (gh CLI, notes generated from merged PRs).

  Both APKs are signed with the release key and its lineage from the signing
  kit (%USERPROFILE%\.replaybox\signing, scripts/create-signing-key.ps1,
  replaybox.signing.* in %USERPROFILE%\.gradle\gradle.properties): v2 by the
  legacy debug key, v3 by the release key, so v1.0.1 installs update in place.

.EXAMPLE
  powershell -ExecutionPolicy Bypass -File scripts\release.ps1 -DryRun
  powershell -ExecutionPolicy Bypass -File scripts\release.ps1
#>
param(
    [switch]$DryRun
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root

function Fail([string]$message) {
    Write-Host "release: $message" -ForegroundColor Red
    exit 1
}

if (-not $env:JAVA_HOME) {
    $env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jre'
}

$line = Get-Content (Join-Path $root 'gradle.properties') | Where-Object { $_ -match '^replaybox\.version=' }
if (-not $line) { Fail 'replaybox.version missing from gradle.properties' }
$version = ($line -split '=', 2)[1].Trim()
if ($version -notmatch '^\d+\.\d+\.\d+$') { Fail "replaybox.version '$version' is not X.Y.Z" }
$tag = "v$version"
Write-Host "release: version $version (tag $tag)"

if (-not $DryRun) {
    $branch = (git rev-parse --abbrev-ref HEAD).Trim()
    if ($branch -ne 'main') { Fail "must run on main, current branch is $branch" }
    if (git status --porcelain) { Fail 'working tree is not clean' }
    git fetch --quiet origin main --tags
    if ($LASTEXITCODE -ne 0) { Fail 'git fetch failed' }
    if ((git rev-parse HEAD).Trim() -ne (git rev-parse origin/main).Trim()) { Fail 'main is not in sync with origin/main' }
    if (git tag --list $tag) { Fail "tag $tag already exists - bump replaybox.version first" }
}

& (Join-Path $root 'gradlew.bat') --no-daemon '-Preplaybox.signing.required=true' testDebugUnitTest assembleDebug assembleRelease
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

gh release create $tag $releaseApk $debugApk --title "Replaybox $version" --generate-notes --latest
if ($LASTEXITCODE -ne 0) { Fail 'gh release create failed (tag is pushed: rerun gh release create by hand)' }
Write-Host "release: published $tag"
