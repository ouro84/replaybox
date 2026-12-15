# PR C — Profile screens

Stacks on PR B (`feat/profile-data`). Spec: the confirmed impeccable brief of 2026-12-15 (picker,
avatar, rail avatar, Paramètres > Profils, name entry), plus Q18 (duplicate names refused).

## Goal

Let the household see, pick, create, rename and delete Profils on the box and on mobile, with
Home, « À suivre », the billboard, pins and the subtitle/audio settings following the current
Profil.

## Architecture

- `ProfileRepository` gains `ProfileResult.NameTaken` (create and rename), comparing names with
  `Titles.normalize` (case and accents ignored). A rename to the Profil's own name is allowed.
- `app/ui/ProfileUi.kt`: pure rules the screens call, unit-tested — picker at cold start only with
  >= 2 Profils, picker initial focus (the Profil just created, else the current one), the « + »
  tile / « Ajouter un Profil » row only under 5 Profils, Options dialog actions (no « Supprimer » on
  the last Profil), focus after a delete, the rail avatar only with >= 2 Profils, the message of
  each `ProfileResult`.
- `NameKeyboard` (next to `SearchKeyboard`): the Search keys + two accent rows, auto capital at a
  word start (after a space or a hyphen), 20 characters, no leading or double space.
- `ProfileAvatar.kt`: the avatar (initial in Paper White on one of 5 DESIGN.md colours), square
  with card corners or round (rail).
- `ProfilePicker.kt`: « Qui regarde ? » overlay drawn by `MainActivity` above the screen stack
  (Home loads underneath at cold start; focus trapped; Back = exit dialog at cold start, close from
  the rail). OK switches, resets the Home state (usual initial focus) and fades out in 300 ms.
- `ProfileScreens.kt`: Paramètres > Profils page and the name entry screen (D-pad keyboard on the
  box, native keyboard on mobile).
- `NavRail`: optional avatar slot first (above « Retour »), label = the Profil name, OK opens the
  picker. Threaded through `HomeScreen` and `MobileRail`.
- `SettingsScreen`: 6 rows (Sous-titres, Profils, TF1+, France TV, M6+, À propos), scrolling on
  the box too, focus restored on the row that opened a page.
- Profil switch propagation: PR B ticks `CatalogStore.updates` and reloads `ProfileSettingsStore`
  on every `currentProfile` change; `MainActivity` also replaces `HomeUiState` (keeping the
  once-per-process refresh flags) so Home starts over for the new Profil.

## Tasks

1. [ ] Plan (this file).
2. [ ] TDD `NameTaken` in `ProfileRepository` (create, rename, own name, accents, case).
3. [ ] TDD `ProfileUi` rules and `NameKeyboard`.
4. [ ] Strings (French, tutoiement, glossary « Profil »).
5. [ ] Avatar + DESIGN.md colours (contrast computed).
6. [ ] Picker overlay + MainActivity wiring + Home reset on switch.
7. [ ] Rail avatar.
8. [ ] Paramètres 6 rows + scroll; Profils page; Options and delete dialogs.
9. [ ] Name entry (box keyboard with accents; mobile EditText).
10. [ ] DESIGN.md component specs + 5 Focus checklist rows (« AVD »).
11. [ ] Gate: `./gradlew --no-daemon testDebugUnitTest assembleDebug`.
12. [ ] AVD `replaybox_tablet` pass (25 min budget, lock file).
13. [ ] impeccable critique/audit pass, then polish pass; fixes.
14. [ ] Push, PR against `main` (stacked on PR B).
