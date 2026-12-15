# Google sign-in and Drive appDataFolder client (1.1.1, PR E) — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: superpowers:test-driven-development. Steps use checkbox (`- [ ]`) syntax.

**Goal:** Replaybox can sign in to one Google account per household with the single scope
`https://www.googleapis.com/auth/drive.appdata`, keep its tokens safe, and read / write / delete one sync file in the
user's Drive `appDataFolder`. No merge logic (PR D, `core/sync`), no scheduling and no settings UI (PR F builds
Paramètres > Synchronisation on the API below).

**Source:** ROADMAP « Synchro (1.1.1) », ADR 0003, `docs/setup/google-sync.md`, CONTEXT.md (Synchro = `Sync`), owner
decisions relayed in the PR E brief (2026-12-15).

**Tech stack:** Kotlin 1.8.10, OkHttp 4.10, kotlinx.serialization 1.5.0, coroutines 1.6.4, security-crypto
(EncryptedSharedPreferences), play-services-auth 20.7.0 (new, phone account picker). JUnit4 + Truth, coroutines-test.

## Global constraints

- English code, comments, tests and commits; conventional commits ending with
  `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.
- Zero network in unit tests: every HTTP test runs through a fake OkHttp `Interceptor` serving fixtures from
  `app/src/test/resources/fixtures/google_*.json`.
- No secret in the repo or in logs. The TV client id / secret come from the Gradle properties
  `replaybox.oauth.tvClientId` / `replaybox.oauth.tvClientSecret` (owner's `%USERPROFILE%\.gradle\gradle.properties`)
  into `BuildConfig`; absent (CI, clones) → empty strings, `syncAvailable = false`, the build still passes. Tokens,
  device codes and user codes never reach a log, an exception message or a fixture.
- compileSdk 33 and AGP 7.4.2 stay. No ROADMAP / PRD / ADR edit.
- Gate: `JAVA_HOME="C:/Program Files/Android/Android Studio/jre" ./gradlew --no-daemon testDebugUnitTest assembleDebug`.

## Facts checked before coding (2026-12-15)

| Question | Answer |
|---|---|
| First play-services-auth with `Identity.getAuthorizationClient` / `AuthorizationRequest` / `AuthorizationResult.getAccessToken()` | **20.7.0** (absent from 20.6.0; checked in the AARs from Google Maven with `javap`). |
| Does it fit compileSdk 33 + AGP 7.4.2? | 20.7.0 has no `aar-metadata.properties` minCompileSdk and depends on fragment 1.0.0 / play-services-base 18.0.1. 21.6.0+ pull kotlinx-coroutines 1.8.0 and kotlin-stdlib 1.8.21 (over the app's 1.6.4 / 1.8.10): avoided. Confirmed by the gate. |
| Device flow with `drive.appdata` | **Rejected** by `POST https://oauth2.googleapis.com/device/code` with the owner's TV client: HTTP 400 `invalid_scope`, « Invalid device flow scope: https://www.googleapis.com/auth/drive.appdata » (measured twice; `drive.file`, `openid`, `email` are accepted with `interval` 5 and `expires_in` 1800). Google's page still lists drive.appdata as allowed. See « Blocker » below. |
| Email without extra scope | `GET drive/v3/about?fields=user(emailAddress)` accepts `drive.appdata` (about.get scope list). No `openid email` scope is added. |
| Drive precondition | Drive v3 `files.update` documents no `If-Match` / etag precondition. `File.version` is « a monotonically increasing version number ». The conditional update is a check-then-write (read `version`, compare, upload): it narrows the window, it is not atomic. |

## Blocker (owner decision needed before PR F)

ADR 0003 assumes `drive.appdata` is allowed in the limited-input device flow; the live endpoint refuses it. This PR
does not change the scope or the ADR. The device flow is built and tested (scope as a parameter, the measured
`invalid_scope` mapped to `GoogleFailure.SCOPE_REJECTED`), so the box will work as soon as one of these is chosen:

1. **Account picker on the box too** (`AuthorizationClient`, Play services on Android TV, Android client of
   `com.replaybox`): keeps drive.appdata everywhere; needs a box check that the Bbox has a Google account and shows the
   consent screen. Device flow kept as a fallback.
2. **`drive.file` everywhere**: the device flow works today, but the file is a visible file in « Mon Drive »
   instead of the hidden `appDataFolder` (ADR change).
3. Ask Google / wait (the documentation and the endpoint disagree).

## Public API (for PR F)

Package `com.replaybox.core.google`:

- `GoogleResult<T>` = `Ok(value)` | `Err(failure: GoogleFailure, message)`; `GoogleFailure` = `OFFLINE`,
  `NEEDS_SIGN_IN`, `RETRY_LATER`, `NOT_FOUND`, `CONFLICT`, `SCOPE_REJECTED`, `DENIED`, `EXPIRED`, `SERVICE`.
- `GoogleAccount` (one per app, `ReplayboxApplication.googleAccount`):
  - `syncAvailable: Boolean`, `state: StateFlow<GoogleAccountState>` (`SignedOut`, `SignedIn(email?, method)`,
    `NeedsSignIn(email?)`).
  - Box: `startDeviceSignIn(): GoogleResult<DeviceCode>` (user code + URL to display),
    `completeDeviceSignIn(code): GoogleResult<Unit>` (polls; cancel the coroutine to abort).
  - Phone: `phoneSignIn(activity): GoogleResult<PhoneSignInStep>` (`Done` or `NeedsConsent(intentSender)`),
    `completePhoneSignIn(data: Intent?): GoogleResult<Unit>`.
  - `signOut()` (revoke + clear; local data kept), `accessToken()` (used by the Drive client).
- `DriveAppDataClient(tokens)`: `find()`, `download(file)`, `create(content)`, `update(fileId, content,
  expectedVersion)`, `clear()`; `DriveFile(id, version, modifiedTime)`, `DriveContent(file, text)`.

## Tasks

- [x] **1. Build config and dependency.** `buildConfigField`s `GOOGLE_TV_CLIENT_ID` / `GOOGLE_TV_CLIENT_SECRET` from
  the Gradle properties (empty when absent, values escaped), `play-services-auth:20.7.0`. Gate builds.
- [x] **2. Results and OAuth wire format (TDD).** `GoogleResult`, `GoogleOAuthApi` request builders (device code,
  device token poll, refresh, revoke) and parsers; fixtures: measured device code + invalid_scope, documented token
  answers (granted, refresh, authorization_pending, slow_down, access_denied, expired_token, invalid_grant).
- [x] **3. Device flow polling (TDD).** `DeviceFlow.await`: waits `interval`, pending → poll again, `slow_down` → +5 s
  for every later poll, `access_denied` → `DENIED`, `expired_token` / deadline (`expires_in`) → `EXPIRED`, success →
  `TokenGrant`, IOException → `OFFLINE`, 5xx → keep polling until the deadline. Virtual time (`runTest`).
- [x] **4. Token store and session (TDD).** `GoogleTokenStore` (interface; `EncryptedGoogleTokenStore`, its own
  encrypted file `replaybox_google_sync`): refresh token, method, email. `GoogleAccount`: access token in memory with
  expiry (60 s margin), refresh on demand (device: token endpoint; phone: silent `authorize`), `invalid_grant` →
  `NeedsSignIn` and stored token dropped, sign-out revokes then clears (revoke failure still signs out), email from
  `about`.
- [x] **5. Drive client (TDD).** Request building (URLs, `spaces=appDataFolder`, `q`, `fields`, multipart create with
  `parents: ["appDataFolder"]`, media PATCH, DELETE) and parsing; 401 → one forced refresh then `NEEDS_SIGN_IN`;
  403 rate / quota and 429 / 5xx → `RETRY_LATER`; 403 auth → `NEEDS_SIGN_IN`; 404 → `NOT_FOUND`; IOException →
  `OFFLINE`; `update(expectedVersion)` mismatch → `CONFLICT`.
- [x] **6. Phone authorizer.** `PlayServicesPhoneAuthorizer` over `AuthorizationClient` (20.7.0), revoke then
  `GoogleAuthUtil.clearToken`; thin, behind the `PhoneAuthorizer` seam tested with a fake.
- [x] **7. SPEC « Google (Synchro) »** with endpoints, parameters, polling rules, error mapping, measured vs documented,
  fixture paths; `ReplayboxApplication.googleAccount`. Gate, push, PR.

## Update after review and owner decision Q26 (2026-12-15)

- **Q26:** the account picker (`AuthorizationClient`, drive.appdata) is used everywhere, box included; the device
  flow is removed (Google refuses drive.appdata to it). No TV client id / secret in `BuildConfig` any more; the
  `replaybox.oauth.*` properties are unused. `syncAvailable` = Play services available. Neutral names:
  `signIn` / `completeSignIn` / `SignInStep`, `AccountPicker` / `PlayServicesAccountPicker` / `PickerAuthorization`.
  Only the measured `google_device_code_invalid_scope.json` fixture stays, as the reason, in SPEC.
- **Review fixes:** Drive refusing the grant (second 401, 403 scope) moves the account to `NeedsSignIn`
  (`AccessTokens.markNeedsSignIn`); a 401 hands back the refused token so concurrent 401s renew once; silent
  renewal pinned to the signed-in account (`setAccount`); `create()` settles a racing duplicate (deletes its own
  newer copy, answers `CONFLICT`); `PLAY_SERVICES_UNAVAILABLE`; picker sign-out reports a revocation that could not
  happen; store writes `commit()`, unreadable store = signed out; sign-in saved before the e-mail is read
  (NonCancellable); grant without drive.appdata refused; `files.list` paginated; 408 → `RETRY_LATER`,
  `storageQuotaExceeded` → `DRIVE_FULL`; `toString` redaction of tokens, e-mails, HTTP bodies and sync text;
  SPEC note on API 26-27 (legacy debug certificate). The release-script OAuth check is moot (no build input left).
