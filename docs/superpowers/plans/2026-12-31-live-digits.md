# Touches numériques (#102, 1.5.0) Implementation Plan

**Goal:** typing the TNT number of a Chaîne opens it, from the Direct player, Home and the « Direct » screen.

**Measured on 2026-12-31 (box, real remote, Direct on screen):** `KEY_1` came from the `Infra-Red` device and
`KEY_5` from `Telecommande` (Bluetooth, which connected in between). Both reached `LivePlayerScreen`'s
`onPreviewKeyEvent` as `KEYCODE_1` and `KEYCODE_5`, down and up. Nothing on the box took them first.

**Criterion:** on the box, 1 then 5 opens LCI, from a Direct, from Home and from the « Direct » screen.

## Decisions (grilling of 2026-12-31)

| Subject | Rule |
|---|---|
| Wait | 2 s, only when the digit can start a known two-digit number (today 1 and 2). 3 to 9 open at once, a second digit too. Computed from the known numbers. |
| OK / Back | OK opens the number now, without pausing. Back clears it and stays. Any other key clears it and does its usual action. |
| Display | The Direct's banner, number typed so far and the Chaîne it would open. The same banner at the bottom of Home and « Direct ». |
| Unknown number | A short message; what plays goes on. |
| Account missing | A short message naming the account and Paramètres; what plays goes on. |
| Chaîne already open | Its banner, nothing restarts. |
| Chaîne hidden by the nightly check | Tried: it plays and comes back to the list, or « Flux indisponible ». |
| Inside the player | Everywhere CH+ works, except with Options open: digits are ignored there. A zap waiting for its Flux is held while typing. |
| Other screens | Ignored: Programme page, replay player, Search, Paramètres, « Qui regarde ? », any dialog. |
| Mobile keyboard | Works where the keys already arrive, numpad included. No design, setting or device check of its own; nothing is shown in the framed (upright) player. |

Set here, not asked: a leading 0 is ignored (0 then 5 is 5); a held digit counts once; a message stays 5 s, like
the banner; Back from the player returns as it does today.

## Constraints

minSdk 26, targetSdk 34, Room stays at version 8 (nothing stored). Zero network in unit tests. No new endpoint.
No merge and no release without Arnaud's word.

## Step 0: mockups, before any code

`impeccable`, within DESIGN.md. At 960 x 540 dp: typing « 1 » over the video, unknown number, account missing,
typing over « Flux indisponible », typing over Home, typing over « Direct ». Validated by Arnaud.

## PR 1: the player (`feat/102-digit-keys`)

1. `LiveSource.directory`: every Chaîne a source can carry (id, name, number), account or not, from the lists
   already in the code. Delegated by `HealthTrackingLiveSource`.
2. `LiveCatalog.byNumber(n)`: `Open(id)`, `AccountNeeded(channel, group)` or `Unknown`. A hidden Chaîne is `Open`;
   without its account it is `AccountNeeded`. Reads no network.
3. `LiveDial` (pure, no Android type beyond key codes): digits, deadline, validation, cancel.
4. `LivePlayerModel.hold()` / `release()`: a pending zap waits while a number is typed, and goes on when it is
   cleared or opens nothing.
5. `LiveKeys`: digits (and numpad) become an action, `NONE` with Options open. OK and Back while typing, their key-up
   included.
6. `LiveOverlay`: the typing and message states.
7. SPEC (measurement, rules), DESIGN (keys, banner), ROADMAP (#102 line and criterion, as decided).

Tests first: `LiveDialTest`, `LiveKeysTest`, `LiveCatalogTest`, `LivePlayerModelTest`.

## PR 2: Home and « Direct » (`feat/102-digit-keys-home`, on PR 1)

1. One key handler and one overlay in `MainActivity`'s screen box, on only when Home or « Direct » is on top, with
   neither the start-up screen nor « Qui regarde ? ».
2. A valid number goes through `onOpenLive`, the existing door to the player.
3. Tests of the rule that says where digits count. ROADMAP box ticked once the criterion is met on the box.

## Checks on the box

- The criterion with the real remote (Arnaud), from the three places.
- 1 then 5 typed fast after the remote slept: the first key came over infrared, the next over Bluetooth, so one may
  get lost while it connects. If so, it is reported before going further.
- Over adb, Replaybox in front before each key: 1 alone, 3, 13, 1 then OK, 1 then Back, digits with Options open.
- The Bbox home tile after the installs. HDMI-CEC stays at 0.

## Review focus

1. OK while typing on Home never opens the focused card, on key-up either.
2. A deadline that fires after the screen was left, or after a zap, opens nothing.
3. A cleared number leaves a held zap on its way, not stuck.
