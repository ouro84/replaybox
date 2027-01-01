---
name: Replaybox
description: French replay (TF1+, France TV) on Android TV, the streaming standard tuned for a 55" screen at 3 m in a dim room.
colors:
  ground: "#0E1013"
  surface: "#181B20"
  surface-raised: "#262A31"
  track: "#3A3F48"
  text: "#F3F4F6"
  text-secondary: "#B8BEC8"
  focus: "#FFFFFF"
  on-focus: "#0E1013"
  accent: "#F2B544"
  error: "#FF9C8F"
  avatar-1: "#2F4A73"
  avatar-2: "#275C5A"
  avatar-3: "#4A3F78"
  avatar-4: "#6B3757"
  avatar-5: "#46592F"
typography:
  display:
    fontFamily: "Roboto, sans-serif"
    fontSize: "40sp"
    fontWeight: 700
    lineHeight: "46sp"
    letterSpacing: "-0.5sp"
  display-compact:
    fontFamily: "Roboto, sans-serif"
    fontSize: "30sp"
    fontWeight: 700
    lineHeight: "36sp"
    letterSpacing: "-0.3sp"
  rail-title:
    fontFamily: "Roboto, sans-serif"
    fontSize: "20sp"
    fontWeight: 500
    lineHeight: "26sp"
  body:
    fontFamily: "Roboto, sans-serif"
    fontSize: "18sp"
    fontWeight: 400
    lineHeight: "26sp"
  body-strong:
    fontFamily: "Roboto, sans-serif"
    fontSize: "18sp"
    fontWeight: 500
    lineHeight: "24sp"
  meta:
    fontFamily: "Roboto, sans-serif"
    fontSize: "16sp"
    fontWeight: 400
    lineHeight: "22sp"
  card-title:
    fontFamily: "Roboto, sans-serif"
    fontSize: "16sp"
    fontWeight: 500
    lineHeight: "22sp"
  label:
    fontFamily: "Roboto, sans-serif"
    fontSize: "14sp"
    fontWeight: 400
    lineHeight: "20sp"
rounded:
  button: "8dp"
  card: "10dp"
  pill: "50%"
spacing:
  xs: "4dp"
  rail-stack: "8dp"
  button-gap: "12dp"
  caption-top: "14dp"
  gutter: "20dp"
  card-gap: "20dp"
  dialog: "24dp"
  safe-vertical: "27dp"
  safe-horizontal: "48dp"
  rail-collapsed: "72dp"
  content-start: "104dp"
  rail-expanded: "232dp"
components:
  button-panel:
    backgroundColor: "{colors.surface-raised}"
    textColor: "{colors.text}"
    typography: "{typography.body-strong}"
    rounded: "{rounded.button}"
    padding: "0 20dp"
    height: "44dp"
  button-panel-focus:
    backgroundColor: "{colors.focus}"
    textColor: "{colors.on-focus}"
    typography: "{typography.body-strong}"
    rounded: "{rounded.button}"
    padding: "0 20dp"
    height: "44dp"
  card-poster:
    backgroundColor: "{colors.surface-raised}"
    rounded: "{rounded.card}"
    width: "116dp"
  card-up-next:
    backgroundColor: "{colors.surface-raised}"
    rounded: "{rounded.card}"
    width: "176dp"
  card-live:
    backgroundColor: "{colors.surface-raised}"
    rounded: "{rounded.card}"
    width: "176dp"
  nav-rail:
    backgroundColor: "{colors.ground}"
    width: "{spacing.rail-collapsed}"
  nav-rail-expanded:
    backgroundColor: "{colors.surface}"
    width: "{spacing.rail-expanded}"
  nav-item:
    textColor: "{colors.text-secondary}"
    typography: "{typography.body-strong}"
    rounded: "{rounded.pill}"
    padding: "0 12dp"
    height: "48dp"
  nav-item-selected:
    backgroundColor: "{colors.surface-raised}"
    textColor: "{colors.text}"
    rounded: "{rounded.pill}"
    height: "48dp"
  nav-item-focus:
    backgroundColor: "{colors.focus}"
    textColor: "{colors.on-focus}"
    rounded: "{rounded.pill}"
    height: "48dp"
  progress-bar:
    backgroundColor: "{colors.track}"
    rounded: "{rounded.pill}"
    width: "120dp"
    height: "4dp"
  stale-notice:
    textColor: "{colors.text-secondary}"
    typography: "{typography.meta}"
    rounded: "{rounded.pill}"
    padding: "4dp 12dp"
  update-chip:
    backgroundColor: "{colors.surface-raised}"
    textColor: "{colors.text}"
    typography: "{typography.meta}"
    rounded: "{rounded.pill}"
    padding: "6dp 16dp"
  freshness-pill:
    backgroundColor: "{colors.surface-raised}"
    textColor: "{colors.text-secondary}"
    typography: "{typography.meta}"
    rounded: "{rounded.pill}"
    padding: "2dp 10dp"
  freshness-pill-on-focused-row:
    backgroundColor: "{colors.surface}"
    textColor: "{colors.text-secondary}"
    typography: "{typography.meta}"
    rounded: "{rounded.pill}"
    padding: "2dp 10dp"
  dialog:
    backgroundColor: "{colors.surface}"
    textColor: "{colors.text}"
    rounded: "{rounded.card}"
    padding: "{spacing.dialog}"
    width: "440dp"
  skeleton-block:
    backgroundColor: "{colors.surface}"
    rounded: "{rounded.card}"
  avatar-large:
    textColor: "{colors.text}"
    typography: "{typography.display}"
    rounded: "{rounded.card}"
    width: "120dp"
    height: "120dp"
  avatar-small:
    textColor: "{colors.text}"
    typography: "{typography.rail-title}"
    rounded: "{rounded.card}"
    width: "48dp"
    height: "48dp"
  avatar-rail:
    textColor: "{colors.text}"
    typography: "{typography.rail-title}"
    rounded: "{rounded.pill}"
    width: "48dp"
    height: "48dp"
---

# Design System: Replaybox

<!-- Recorded from the shipped Home build (HomeScreen.kt, NavRail.kt, Theme.kt) and the on-device captures in .impeccable/review/, 2026-11-06. Units are Android dp and sp. The Bbox renders a 960x540 dp canvas at 320 dpi, so 1 dp = 2 px on the 1080p panel. -->

## Overview

**Creative North Star: "The Short Path"**

The screen is a short path to the video. Replaybox runs the category standard (Netflix rail grammar, Apple TV's large legible cards and calm type) on a cool near-black ground. Nothing on screen moves until the remote moves it. The billboard does not rotate, trailers do not autoplay, and rails never reorder. The artwork carries the color. The interface around it is quiet neutral tones with one amber accent and a white focus.

Density is tuned for two viewers on a sofa 3 m from a 55" panel. Type starts at 14 sp and body text sits at 18 sp. Cards are large enough to read from across the room. Everything sits inside the 5 % overscan-safe frame. The top half of Home is a detail panel that names whatever has focus: title, a single metadata line, and either the synopsis or the remaining time. The Programme posters themselves carry no captions.

Depth comes from tonal surfaces and gradient scrims over key art, not from shadows. Focus is the loudest thing on screen: a white ring held 3 dp off the artwork plus a 1.1 scale. A focused button fills white with dark text.

**Key Characteristics:**
- Cool near-black ground, never pure black, with three tonal steps above it.
- One amber accent, used only for Progression and the current navigation destination.
- White focus, always paired with scale or an outline, never color alone.
- Key art bleeds in from the top right under left-to-right and top-to-bottom scrims.
- Stable, predictable rails. Focused cards pivot to a fixed edge, and the previous card hides fully behind the column clip.
- Roboto throughout, sp scale with a 14 sp floor.

## Colors

A cool, low-chroma neutral ramp with one warm accent. The key art supplies all other color.

### Primary
- **Screen White** (focus): The focus color. It is used for the focus ring around cards, the fill of a focused button, nav item or chip, and nothing else. Material `primary` maps to it.

### Secondary
- **Progression Amber** (accent): The single accent. It fills the progress bar on « À suivre » cards in progress and in the detail panel, and it tints the icon of the current navigation destination. Material `secondary` maps to it.

### Neutral
- **Night Ground** (ground): The app background and the base color of every scrim. It is cool near-black, never pure black, which avoids OLED smear and harsh edges. It also serves as the 72 % dim behind the expanded nav rail and the 85 % backing of the stale-catalog pill.
- **Slate Surface** (surface): Expanded nav rail panel, dialog body, skeleton placeholders, and the freshness pill on a focused Épisode row.
- **Raised Slate** (surface-raised): Resting button, update chip, freshness pill and selected-nav pill fill, and the card plate shown under loading or missing art.
- **Track Grey** (track): The unfilled part of every progress bar.
- **Paper White** (text): Titles, rail titles, card titles, button labels, and remaining time in the detail panel. 17.3:1 on ground.
- **Mist** (text-secondary): Metadata line, synopsis, card captions, stale notice, freshness pill text, unselected nav labels and icons. 10.2:1 on ground (AAA), 7.6:1 on Raised Slate, 9:1 on Slate Surface.
- **Ink on White** (on-focus): Text and icons on a white focus fill. Same value as ground.
- **Soft Coral** (error): Error text. Supplied through the Material color scheme and used outside Home only.

### Avatar
Five plates for the Profil avatars (`Rb.avatars`, indexed by the Profil's `colorIndex`, picked at creation at random among the colours no live Profil wears yet, so two avatars side by side differ until all five are taken). Deep and low-chroma so the initial reads like a title on art, spread around the wheel but never amber (The One Amber Rule) and never coral or red (Soft Coral is the error). Paper White initial on each, all above the 4.5:1 floor and close to the 7:1 of The Contrast Floor Rule:
- **Bleu nuit** (avatar-1, #2F4A73): 8.1:1.
- **Sarcelle** (avatar-2, #275C5A): 6.9:1.
- **Indigo** (avatar-3, #4A3F78): 8.4:1.
- **Prune** (avatar-4, #6B3757): 8.3:1.
- **Mousse** (avatar-5, #46592F): 7.0:1.
They never colour anything but an avatar plate.

### Named Rules
**The One Amber Rule.** Amber marks Progression and the current navigation destination, nothing else. It never appears on buttons, focus, badges or text.

**The No Pure Black Rule.** The darkest value in the system is the ground (#0E1013). Scrims fade into the ground, never into #000.

**The Contrast Floor Rule.** All running text and metadata reach 7:1 on the surface they sit on. Text over key art sits on the scrim side, where the ground is at 92 % opacity or more.

## Typography

**Display Font:** Roboto (platform default, no custom family loaded)
**Body Font:** Roboto
**Label/Mono Font:** none distinct

**Character:** A single-family system. Hierarchy comes from size and weight steps (Bold, Medium, Regular), as on the Android TV home itself. Display titles carry slight negative tracking.

### Hierarchy
- **Display** (Bold 700, 40 sp, 46 sp line): The title of the focused or billboard item in the detail panel. One line.
- **Display Compact** (Bold 700, 30 sp, 36 sp line): Replaces Display when the title overflows one line. Up to two lines, then ellipsis.
- **Rail Title** (Medium 500, 20 sp, 26 sp line): Rail headings ("À suivre", "Favoris", Genre names), Genre tiles and dialog titles.
- **Body** (Regular 400, 18 sp, 26 sp line): Synopsis (max 2 lines in a 540 dp column), dialog hint, empty-catalog line.
- **Body Strong** (Medium 500, 18 sp, 24 sp line): Metadata line under the title ("France 3 · Policier & Thriller"), button labels, nav labels.
- **Meta** (Regular 400, 16 sp, 22 sp line): Remaining time ("34 min restantes"), stale notice, update chip.
- **Card Title** (Medium 500, 16 sp, 22 sp line): Title under an « À suivre » card or a grid poster, on missing-art plates, and the « Tout voir » card label.
- **Label** (Regular 400, 14 sp, 20 sp line): The floor. Defined and mapped to Material `bodySmall`/`labelSmall`, but not used on Home.

The Material3 mapping covers screens that still read `MaterialTheme.typography`: headlineLarge = Display, headlineMedium = 32/38 sp Bold, headlineSmall = 24/30 sp Medium, titleLarge = Rail Title, titleMedium and labelLarge = Body Strong, bodyLarge = Body, bodyMedium and labelMedium = Meta, bodySmall and labelSmall = Label.

### Named Rules
**The 14 sp Floor Rule.** Nothing renders below 14 sp. Running text is at least 18 sp, and secondary metadata is at least 16 sp. In portrait, held in the hand, running text is at least 16 sp and metadata sits on the floor (see Portrait).

**The Wrap, Don't Truncate Rule.** A long display title steps down to Display Compact on two lines before anything is cut.

**The Name Once Rule.** The Chaîne is named once, in the metadata line under the title, never as an eyebrow above it and never repeated on the card. A live card is the exception: there the Chaîne is the content, so it is the card's title.

## Layout

**Canvas.** 960x540 dp. The overscan-safe insets are 5 %: 48 dp horizontal (safe-horizontal) and 27 dp vertical (safe-vertical).

**Columns.** A collapsed nav rail (72 dp) is pinned at the left over the content. The content column starts at content-start minus gutter (104 − 20 = 84 dp) and clips there. Rail titles, cards and detail text all align at 104 dp because they carry a 20 dp start padding (gutter) inside the column. The gutter equals the card gap (20 dp), so a card that scrolls off sits fully under the clip edge.

**Detail panel.** Top 252 dp of the screen (about 47 %). Text block is 540 dp wide, starting 27 + 8 dp from the top. Title, then metadata (4 dp above), then synopsis (6 dp above) or remaining time and progress, then the button row (16 dp above, 12 dp between buttons). The stale notice and the update chip stack at the top right, inside the 48 dp safe edge.

**Backdrop.** The 16:9 key art is 640 dp wide (360 dp tall), anchored top right, and crossfades with focus.

**Rails.** A vertical list with 8 dp between rails and a 27 dp bottom inset. Each rail has a title (4 dp top) over a horizontal row with 14 dp top and bottom padding. That padding leaves room for the scale and the ring. The row has a 20 dp start, a 48 dp end and a 20 dp card gap. The next card peeks at the right edge.

**Pivots (measured on the Bbox).**
- Column pivot: 0.16 of the column height. The focused rail lands about 45 dp below the top, so its rail title stays visible.
- Row pivot: 0.015 of the ~876 dp row. tv-foundation positions the *scaled* (1.1) card. At 0.015, the card at rest sits about 19 dp inside the row, and the previous card ends under the column clip at 84 dp. A value of 0.021 left an 8 px sliver of the previous card. Do not raise it.

**Responsive.** A single fixed TV canvas, without breakpoints, on the box and in landscape. A phone held upright has its own layout: see Portrait.

### Named Rules
**The Clean Edge Rule.** The gutter equals the card gap (20 dp), and the row pivot is 0.015. No sliver of a previous card shows at the left edge.

**The Overscan Rule.** Every text and focusable element sits within 48 dp horizontal and 27 dp vertical of the screen edge. Only the backdrop art bleeds.

## Elevation & Depth

The system is flat. No shadows are used anywhere. Depth comes from three things. Tonal steps take the ground to surface, to raised surface, to track. Gradient scrims separate text from key art. Focus scale lifts the focused element.

### Scrims
- **Horizontal scrim** over the backdrop: ground at 100 % (0) → 92 % (0.3) → 60 % (0.55) → 10 % (0.85) → transparent (1).
- **Vertical scrim** over the backdrop: transparent (0) → ground at 35 % (0.55) → ground at 100 % (1). The art dissolves into the rails.
- **Nav dim:** ground at 72 % over the whole content while the rail is expanded, animated in 200 ms.
- **Dialog dim:** the platform Dialog dim behind the remove dialog.
- **Genre cover scrim:** see Genres; transparent → ground 35 % → 92 % → 100 %, keyed to the name.

### Named Rules
**The Scrim, Not Shadow Rule.** Separate layers with ground-colored gradients and tonal fills. A drop shadow never appears.

**The Lift Is Focus Rule.** Only focus changes an element's scale: 1.1 for cards and 1.06 for buttons, in 200 ms.

## Shapes

Soft, consistent corners in the 8 to 12 dp band. Cards use 10 dp (card), panel buttons 8 dp (button), and nav items, chips, the stale pill, progress bars and skeleton title bars are fully rounded (pill). Card art clips to the card shape. The progress bar on an « À suivre » card runs flush along the bottom edge inside that clip.

### Named Rules
**The Concentric Ring Rule.** The focus ring is drawn outside the art, never over it. It has a 3 dp white stroke and sits 3 dp beyond the card edge. Its corner radius is the card radius plus its reach (10 dp + 4.5 dp), so ring and card stay concentric.

## Components

### Buttons (panel button)
Quiet at rest, unmistakable on focus.
- **Shape:** gently rounded (8 dp), 44 dp tall, 20 dp horizontal padding.
- **Rest:** raised slate fill, Paper White Body Strong label. Optional leading play icon (24 dp, 8 dp gap) on the play actions only ("Reprendre", "Lecture", "Lire maintenant").
- **Focus:** white fill, ink label and icon, scale 1.06 in 200 ms.
- **Variants:** none. Dialog actions ("Marquer comme vu", "Retirer de la liste") use the same style as "Annuler". Initial focus goes to "Annuler".

### Cards
- **Poster card (Programme):** 3:4, 116 dp wide, 10 dp corners, no caption. The detail panel names the focused item.
- **« Tout voir » card:** ends a Home Genre rail only when the rail is truncated (more Programmes than its 40 cards); a complete rail has none. Same size as a poster (116 dp, 3:4, 10 dp corners), Raised Slate plate, « Tout voir » centred in Card Title, Paper White. Card focus. While focused, the detail panel shows the Genre name alone. OK opens the « Tout voir » grid of that Genre.
- **« À suivre » card (Épisode):** 16:9 thumbnail, 176 dp wide, 10 dp corners. Below it, 14 dp down: the Programme title (Card Title, Paper White, 1 line), then one line. It shows no Chaîne. One card per Programme.
  - **In progress:** a 4 dp progress bar along the bottom edge (amber over track) and the remaining time in words (Meta, Mist). When the Épisode ends within 7 days, a freshness pill (« Dernier jour », « Plus qu'un jour », « Plus que N jours ») replaces the remaining-time line, 2 dp below the title, never next to it; the bar stays. « Hier soir » and « Nouveau » never appear on these cards.
  - **New Épisode of a pinned Programme:** no bar. Its freshness pill (« Hier soir », « Nouveau » or the expiry, the one `FreshnessPolicy` picks), else its label in Meta Mist: « S2 E4 · Titre » with the numbers the Chaîne gives (the title alone when it already reads « S02 E04 » or a number is missing).
- **Live card (Chaîne in Direct):** 16:9 Raised Slate plate, 176 dp wide in Home's row (as the « À suivre » cards above it), 10 dp corners. The logo is centred on it, fitted in 112 x 48 dp: France TV's light logos read on the slate, LCI's opaque rectangle sits on it as a plate of its own. No programme image on the card: it is the backdrop of the detail panel. Below, 14 dp down, three lines: « 2 · France 2 » in Card Title Paper White (the name alone without a TNT number), the current programme in Meta Mist, its hours in Meta Mist (« 20:55 – 22:40 »), each on one line.
  - **Broadcast bar:** 4 dp along the bottom edge, inside the card clip, Paper White over the track, as the live player's programme bar. Never amber: it says how far the broadcast is, not a Progression (The One Amber Rule). Its words are the hours below. It moves twice a minute, by redrawing only.
  - **Programme unknown** (not answered yet, a source down, the programme over): « En direct » in place of its title, no bar, and an empty third line, so nothing moves when it comes back.
  - **No logo, or one that fails:** the Chaîne's name, bottom-left, as on missing art.
  - **Regional antenna (« Ma région », issue #116):** right after France 3. « 28 · Bretagne » (its short name), « France 3 · En direct », an empty third line and no bar: it has no programme guide. Regions that share a page share its logo; the title tells them apart. The detail panel and the player say « France 3 Bretagne ». An antenna of La 1ère (« Mon territoire ») reads the same, last in the row: « 29 · Mayotte », « La 1ère · En direct ».
  - **OK** opens the live player; held, it opens it on release, as on a poster card. No options, on MENU or a long press: a Chaîne has no Progression to mark and nothing to take off the row.
- **Focus:** scale 1.1 in 200 ms plus the concentric white ring (see Shapes).
- **Missing art:** a flat raised-slate plate with the title in Card Title, bottom-left, 12 dp inset, max 3 lines.
- **Options key** on an « À suivre » card opens its options dialog (see Options dialogs).

### « À suivre » rail
The first rail of Home, replacing « Reprendre ».
- **Content:** the Épisodes in progress (one per Programme, the « Reprendre » rule), plus for each pinned Programme without one its next Épisode: for a series, the Épisode after the last one watched (95 % or marked watched), only once one was watched, across Saisons; for a magazine, the newest unwatched Épisode broadcast 7 days ago or less. Expired Épisodes never appear; an Épisode in progress whose M6+ or RMC+ account is missing on this device waits for it, off the rail and the billboard, unless its Téléchargement plays; a dismissed Épisode stays off until its Programme offers another one.
- **Order:** the most recent event first: last playback for an Épisode in progress, broadcast (else publication) for a new one. The order only changes when the data does, never by algorithm.
- **OK:** an Épisode in progress resumes at once; a new Épisode plays from the start, both without the Reprendre / Débuter prompt.
- **Freshness:** each time Home opens, pinned Programmes whose Épisodes are older than 12 h refetch in the background, three at a time. The rail updates in place without moving focus; a failure keeps the cache and shows nothing.
- **Focus line:** the card keeps its focus when its content changes (one key per Programme, so an Épisode in progress that becomes the next one stays focused); after a dialog action takes the card off, focus returns to the billboard. In Favoris and the Genre rails, when the focused card goes (removed on its page, no longer listed), focus moves to the card that took its place, else to the last one; the billboard when the rail is empty.

### « En direct » rail
Right under « À suivre », else first. The Chaînes that can be played, in TNT order, never reordered by use. Hidden while no Chaîne is known, and while the skeletons show. It does not need the replay catalogue: with « Catalogue indisponible », it sits under « Réessayer », one DOWN away; « Réessayer » keeps the initial focus, and Back from the row returns to it.
- **Arrival:** the Chaînes kept on the device show with Home's own rails, which never wait for them; the programmes follow from the network. A row that comes later never moves what the viewer is on. Above the first visible rail it slips in unseen, one UP away; on the billboard with the list at rest, Home shows it at once, back at the top if it is the first rail; under « À suivre » while the focus is lower, it waits until the focus or the list goes back up.
- **Refresh:** only while Home or « Direct » is on screen, at the end of the earliest programme, once a minute at most. Only the cards that changed are drawn again; the focus, the scroll and the logos stay.
- **Focus line:** the focus enters the row on the last Chaîne this Profil watched on this device, app restarts included; once a card of the row was focused, on that card, until a Chaîne plays. No longer listed: the first Chaîne. The row scrolls only as far as needed to show it; on a phone, once, then only after another Chaîne played, so the viewer's own scroll stays. Home's initial focus does not change: the billboard, and without one the first card, so the row's when it is first. Back from another card of a first row goes to that one before it asks to quit. The billboard never shows a Chaîne.
- **Detail panel:** the programme's title, « France 2 · 20:55 – 22:40 », the Épisode when it says more, the programme image as backdrop. Without a programme, the Chaîne's name over « En direct ». It follows the focused Chaîne live.

### Detail panel (billboard)
The top of Home always describes something. On launch it shows the first « À suivre » item with its primary action focused, plus "Épisodes": "Reprendre" (play icon) then the remaining time and a 120 x 4 dp progress bar for an Épisode in progress; "Lecture" (play icon) for a new Épisode, whose metadata line reads « Chaîne · S2 E4 · Titre » over its synopsis. With no « À suivre » item, it falls back to the most recently pinned favourite with a single "Épisodes" button. When a card has focus, the panel shows that card instead: the synopsis for a Programme, the remaining time and progress for an Épisode in progress, the label and synopsis for a new Épisode. In that state the panel has no buttons. With nothing to show, the panel is empty and focus starts on the first card. When « À suivre » arrives after Home is on screen (first launch after the local handoff: it waits for the Épisode lists) while the viewer is still at the top (focus on the billboard or in the first rail, list not scrolled), Home returns to the top so the new rail shows and the billboard follows it; the focused primary button keeps the focus through the switch. Never once the viewer scrolled down or went deeper.

### Progress bar
A 4 dp pill, amber fill over the track, always paired with the remaining time in words ("34 min restantes", "1 h 05 restantes", "Moins d'une minute"). Progression is never coded by the bar alone.

### Navigation (nav rail)
- **Collapsed (content focused):** 72 dp, on the ground, icons only, 24 dp. Five destinations in this order: Accueil (Home), Direct (Material « Live TV »: a television with its aerial and a play triangle), Genres (Material « Category »: triangle, circle, square), Recherche (Search), Paramètres (Settings). Items are 48 dp pills with 12 dp inset and 8 dp spacing, starting 27 + 72 dp from the top.
- **Expanded (focus inside):** widens to 232 dp over a slate-surface panel in 200 ms, labels fade in ("Accueil", "Direct", "Genres", "Recherche", "Paramètres", Body Strong, 16 dp after the icon), and the content dims to 72 %.
- **Selected:** raised-slate pill, amber icon, Paper White label.
- **Focused:** white pill, ink icon and label, scaled 1.06 over 200 ms (same lift as panel buttons), so focus never relies on color alone.
- **Entry:** focus entering the rail always lands on the current destination.
- **Mobile (`RailMetrics.mobile`):** items reach at least 48 real dp: 48 / canvas scale rounded up to 8 dp, icon half the item, rail = item + 2 × 12 dp, first item one item + 8 dp below the top (room for the back arrow), content-start = rail + 32 dp. Pixel 7 landscape (383 dp window, scale 0.709): 72 dp items (51 real dp), 36 dp icons, 96 dp rail, content at 128 dp. « Téléchargements » sits between Recherche and Paramètres, on phone and tablet only: the box downloads nothing. With the avatar, « Retour » and six destinations are eight slots: when they do not fit the canvas at 8 dp apart, the gap tightens, then the items lose height, down to five sixths (at least 40 real dp), and keep their 48 real dp of width. On the Pixel 7: under 1 dp apart without the avatar, 45 real dp tall with it. The back slot counts even when empty, so the destinations never move between screens. A window still too short (under 360 dp: a phone 360 dp wide reports about 336) scrolls the rail; at rest, more than half of Paramètres still shows there, and all of it without the avatar.
- **Profil avatar (2 Profils or more):** the current Profil's round avatar (48 dp on the box, the rail item size on mobile, initial in Rail Title) takes the first slot, above « Retour » on mobile; everything below moves down one slot, the top padding stays. Never selected (no pill, no amber). Focus keeps the avatar colour and adds the white ring 3 dp outside plus the 1.06 lift. Expanded: the Profil name in Body Strong Paper White, 16 dp after it. OK opens « Qui regarde ? ». Rail entry still lands on the current destination. With one Profil the slot does not exist.
- **Back (mobile, every screen but Home and the player):** a « Retour » arrow (system Back) in the slot above Accueil, same pill size, Mist icon on the ground, never selected. No pressed state (like the destinations, the screen change answers the tap) and no hairline: the 8 dp rail-stack gap and the glyph set it apart; the destinations never move for it. Expanded (D-pad on mobile): label « Retour », Body Strong Mist like an unselected destination; never the focus entry.

### Status line and chips
- **Stale notice:** Meta in Mist on an 85 % ground pill, 12 dp x 4 dp padding, top right. Copy: "Catalogue du 05/11 · TF1 injoignable" (plural "injoignables"). It is not focusable.
- **Handoff notice:** the stale notice's pill (Meta in Mist, 85 % ground, 12 dp x 4 dp), under it, 8 dp apart, end-aligned within 340 dp, on two lines broken by the copy itself. The 340 dp grow by the text ratio on the compact canvas, like every text width sized for TV, so on a phone each copy line still holds on its own line (the same for the sync reconnect and sync notices). On the new package, once the local handoff is done and while com.replaybox is still installed: « Tout est repris de l'ancienne Replaybox. » / « Ouvre-la pour la désinstaller. » (the old app then shows the Moved screen and its uninstall button). While the handoff is owed and com.replaybox is older than 1.1.1: « Mets à jour l'ancienne Replaybox » / « pour tout reprendre ici. ». Once the old-app update chip is ready, the line shortens to its lead-in, « Pour tout reprendre ici : », right above the chip, which names the action: the « why » stays on screen, the « what » is said once. While the import runs again in the process (com.replaybox just gained its export): « Transfert depuis l'ancienne Replaybox… », one line, until the restart that follows it; Home never looks empty without a word. Read again each time Home starts. It is not focusable.
- **Sync reconnect notice:** the same pill and place, under the handoff notice, 8 dp apart, end-aligned within 340 dp, two lines, in Mist: an invitation, not a problem, so never Soft Coral. On the new package only, once the local handoff is done and while the Synchro is signed out (the Google connection never comes over): « Reconnecte la Synchro. » / « Voir Paramètres > Synchronisation. ». It shows on the first three Home openings (the app coming to the foreground on Home: a cold start or a return after more than 30 s in the background; not a return from the system installer or a quick switch, nor a return to Home from a Programme, the player or Paramètres) and stays through each of them, then never again; and never past seven days after it first showed, whichever ends first (decision of 2026-12-20). It goes as soon as the Synchro is signed in, and never shows again on that device, even after a later sign-out. Never on an install without handoff, never for a household that came from com.replaybox older than 1.1.1 (it never had the Synchro), never while the account is read, and not when Google asks for a new sign-in (the sync notice says it). It is not focusable: the action lives on the page.
- **Sync notice:** the same pill and place, under the stale, handoff and sync reconnect notices, 8 dp apart, end-aligned within 340 dp, two lines. The text is Soft Coral (Rb.error), like the « Synchronisation » row summary: it only shows for a problem the user must act on (reconnection, Drive full, a newer Replaybox, unreadable data, the device clock, Play services, Replaybox not set up with Google), never offline or « Google busy », which heal alone, never while a Sync runs, and never for the pause after a clear. Line one names it (« Synchro : reconnecte-toi à Google. », « Synchro : ton Google Drive est plein. », « Synchro : mets à jour Replaybox. », « Synchro : données illisibles. », « Synchro : vérifie la date et l'heure. », « Synchro : Google Play ne répond pas. », « Synchro : pas encore configurée chez Google. »), line two points to the fix: « Voir Paramètres > Synchronisation. ». It is not focusable: the action lives on the page. It goes as soon as a Sync succeeds or the account signs out.
- **Update chip:** a focusable pill with 16 dp x 6 dp padding, 8 dp under whatever sits above it (none when it is the first element). It shows "Mise à jour %s prête" and then "Installer" in Medium, 12 dp apart. At rest it has a raised-slate fill. On focus it turns white with ink text and scales 1.06 over 200 ms, like panel buttons. It is never the initial focus. OK (box) or a tap (mobile) hands the APK to the system installer.
- **Old-app update chip:** the update chip's pill, fill, focus and press, above it when both show. On the new package only, while the handoff is owed and com.replaybox is older than 1.1.1, once com.replaybox's 1.1.1 APK is downloaded: « Mettre à jour l'ancienne Replaybox » then « Installer ». The handoff notice above it shortens to « Pour tout reprendre ici : ». The press opens the system installer, which updates com.replaybox in place and returns to the new package (never its own « Ouvrir / Terminé » screen, whose « Ouvrir » would land on com.replaybox's Moved screen); the new package imports at once (the package broadcast, or the return to the foreground), says « Transfert depuis l'ancienne Replaybox… » meanwhile, and restarts on the imported data; the chip is gone. Never the initial focus.
- **Offline chip (phone and tablet):** the update chip's pill, « Pas de réseau » then « Voir les Téléchargements », while there is no network. A tap opens « Téléchargements ». In portrait it sits under the billboard's buttons, like every notice.
- **Order and focus:** top to bottom, stale notice, handoff notice, sync reconnect notice, sync notice, offline chip, old-app update chip, update chip: the pills that only inform, then the ones that act, nearest the content. They never all show: the old-app chip needs the handoff owed, the reconnect notice needs it done; the reconnect notice needs the Synchro signed out, the sync notice an account signed in or asked to sign in again. The tallest real stack (stale, handoff done, reconnect, update chip) is about 180 dp and fits the 252 dp panel. The chips are the only focus targets of the status line (code, not checked on the box): the D-pad reaches them by direction like any target of Home (RIGHT from the billboard buttons, UP from the cards beneath them), never by default, and UP or DOWN moves between two chips. A chip that goes while it has focus (back from the installer, com.replaybox's update makes its chip go) gives the focus back to what Home remembers: the card or billboard button last focused, else the billboard's primary, else the first card. On mobile each chip's tap target reaches 48 real dp in height (the compact canvas scales it), the pill at its top, which keeps its look and the 8 dp gap above it; the extra height goes below the pill.

### Options dialogs
Three gestures open the same dialog on an « À suivre » card, on an Épisode row and on a Saison pill of the Programme page: the remote's Options key (MENU), holding OK for 500 ms, and a long press on a touch screen. Touch screens also show a ⋮ button on each Épisode row and at the right end of the Saisons' line. The box shows none: it would add stops to the D-pad's way.
- **Holding OK:** the dialog opens at 500 ms, the key still down; the release then does nothing. A shorter press plays or selects on release, as before. « Annuler » has the focus when the dialog opens, so the dialog takes OK from the first new press only: what is left of the press that opened it closes nothing. In the player, holding OK still plays or pauses once.
- **Panel:** slate surface that hugs its content, 440 dp at most (a longer title wraps to its second line there), 10 dp corners, 24 dp padding. « Quitter Replaybox ? » is about 260 dp wide (measured on the box), never a wide panel with a void on the right. Title in Rail Title (2 lines), an optional hint in Body Mist (2 lines), then the panel buttons 24 dp below, 12 dp apart.
- **Order and focus:** « Annuler » comes first and takes the initial focus. One action sits in a row next to it when both labels fit whole in the panel; « Marquer la Saison comme vue » does not (measured on the box). Else, and with two or more actions, the buttons stack, all as wide as the widest.
- **« À suivre » card:** title = the Programme, hint = the Épisode title. Buttons « Annuler », « Marquer comme vu », « Retirer de la liste ». Both actions take the card off the rail (a pinned series then offers its following Épisode). « Retirer de la liste » forgets the Progression of an Épisode in progress, and on any card records the Épisode as dismissed for its Programme (stored on the box), so the same Épisode is not offered again; a newer one is. Focus then goes back to the billboard, as after a removal.
- **Exit dialog:** Back from the top of Home reuses the panel with no hint: title « Quitter Replaybox ? », buttons « Annuler » and « Quitter ».
- **Épisode row:** title = the Épisode. Buttons « Annuler » and « Marquer comme vu », or « Marquer comme non vu » on a watched row. Focus returns to the row. On the box, a Programme with a single Saison has no pill: this dialog then also carries the Saison's actions, below.
- **Saison:** title = the Saison (« Saison 4 »). « Marquer la Saison comme vue » shows when an Épisode is left to watch, « Marquer la Saison comme non vue » when one has a Progression: a Saison watched in part, or just started, has both. Each asks to confirm: « Saison 4 : marquer comme vue ? », the count in the hint (« 12 Épisodes passeront en « Vu ». »; « La Progression de 12 Épisodes, vus ou commencés, sera oubliée. »), « Annuler » (initial focus) and « Marquer comme vue » / « non vue ». Only the Épisodes the page lists are marked; one already watched keeps its date. On a pill not selected, the Saison is selected first and the dialog opens once its Épisodes are read. Focus returns to the pill.
- **Télécharger (phone and tablet, issue #62):** first action of both menus. On an Épisode, « Télécharger (environ 640 Mo) »; without the size when the length is unknown, or when another Profil already has the file. Once asked for, « Supprimer le Téléchargement » comes last instead; on a failure « Réessayer le Téléchargement » comes first. On a Saison, « Télécharger la Saison », while an Épisode is left to watch and to download; it asks to confirm: « Saison 4 : télécharger ? », « 5 Épisodes non vus, environ 3,3 Go. », « Annuler » and « Télécharger ». An Épisode its Provider refused to let go offers nothing, without a word.
- **Pas assez de place:** « Il faut environ 3,3 Go. Il reste 2,1 Go libres, dont 500 Mo gardés pour ton téléphone. » (« ta tablette » on one), « Annuler » and « Voir les Téléchargements ». With a queue: « Il faut environ 3,3 Go, en plus des 2 Go déjà en attente. » Under 500 MB: « Il ne reste que 200 Mo libres, et 500 Mo sont toujours gardés pour ton téléphone. » Nothing is added, and nothing is deleted for the viewer. This hint may take five lines.
- **Marquer comme vu** stores the Progression at 100 %. The Épisode leaves « À suivre » and its row reads « ✓ Vu » with the full Mist bar. **Marquer comme non vu** forgets the Progression.

### Freshness pill
At most one per Épisode (`FreshnessPolicy`): « Dernier jour », « Plus qu'un jour » / « Plus que N jours » (7 days at most), « Hier soir » (broadcast yesterday from 18:00), « Nouveau » (online less than 48 h).
- **Look:** Meta in Mist on a Raised Slate pill, 10 x 2 dp padding. Never amber, never an alert colour: the One Amber Rule holds.
- **On a focused Épisode row:** the row plate is Raised Slate too, so the pill fill steps down to Slate Surface.
- **Where:** at the end of the Épisode row's meta line, 12 dp after the text, and on « À suivre » cards (expiry only on an Épisode in progress, see Cards). Nowhere else: not on posters, the billboard or the detail panel.
- **Watched rows:** no pill. « ✓ Vu » already says enough.

### Expired Épisodes
An Épisode whose known end of availability has passed leaves « À suivre » and the billboard. Its Progression stays stored. It is not listed on the Programme page either, even while the 12 h cache still holds it. An Épisode with no known end (M6+, or missing from the cache) never counts as expired.

### Skeleton
Shown only on a cold first launch with an empty cache. It uses the same geometry as real rails: a 16 dp pill title bar, then a row of slate-surface cards. The first rail holds 16:9 cards at 176 dp, the second 3:4 cards at 116 dp. There is no spinner and no shimmer.

### Copy
French, tutoiement, glossary terms capitalized (Chaîne, Programme, Saison, Épisode, Flux, Progression, Genre). Time is written in words. Sources and dates are stated plainly.

### Programme page
The same world as Home, one level down. Verified on the Bbox (2026-11-06).

**Hero.**
- Key art 640 dp at the top right, with the Home scrims.
- Title in Display (stepping to Display Compact on two lines), then « Chaîne · Genre » in Body Strong Mist, then a synopsis of up to 3 lines in Body Mist.
- Two panel buttons:
  - the primary, with the play icon, follows a cascade: « Reprendre » on the newest unfinished Épisode of this Programme; else « Lecture » on the next unwatched Épisode after the last watched one (95 % or marked watched), across Saisons in their number order; else « Lecture » on the first Épisode of the first Saison for a series, the newest Épisode for a magazine;
  - the secondary is « Ajouter aux Favoris » / « Retirer des Favoris », with no icon: the words of the Direct and of the « Favoris » rail (issue #110; « Épingler » / « Épinglé » until 1.4.0).
- 14 dp below the buttons, a line names what the primary plays: a 120 dp progress bar plus « Épisode · 3 min restantes », or « S2 E4 · Titre » with the numbers the Chaîne gives (the title alone when it already carries them or one is missing).
- Initial focus goes to the primary.

**Reprendre plays at once.** A « Reprendre » action (billboard, « À suivre » card, Programme hero) resumes without the player's Reprendre / Débuter prompt. Opening an Épisode row keeps the prompt, with the position written as the player clock (« 0:45 »). « Lecture » on the hero plays from the start.

**Saisons.** Pills only when there is more than one Saison; otherwise an « Épisodes » Rail Title.
- Focused: white fill with a 1.06 lift.
- Selected: raised slate. On opening, the selected Saison is the one holding the primary's target, not necessarily the first listed.
- Other: Mist with no fill.
- Watched: a Saison whose listed Épisodes are all watched carries a 20 dp check 8 dp before its label, in the label colour (shape, never colour alone). Nothing else changes on the rows.
- Selection happens on OK, never on focus, so crossing the pills fires no request. Focus stays on the pill while its Épisodes load.

**Épisode row.** A 208 dp 16:9 thumbnail at 104 dp, then 32 dp of space, then:
- the title in Body Strong (2 lines);
- the meta line in Meta Mist: « 02/11/2026 · 4 min », plus « · 3 min restantes » or « · ✓ Vu », then the freshness pill when there is one;
- the synopsis in Body Mist (2 lines).

The Options key or OK held on a row opens its options dialog (« Marquer comme vu » / « Marquer comme non vu »), and on a Saison pill the Saison's. In landscape on a phone or tablet, a ⋮ button ends each row and the Saisons' line, or the « Épisodes » title of a single Saison.

Duration is rounded up, so 3 min 45 s reads « 4 min ».

**Progression on a row.** In progress: an amber bar along the thumbnail plus the remaining time in words. Watched (95 % or more): a full bar in Mist plus a check and « Vu ». Never amber, never dimmed.

**Row focus (second focus idiom).**
- The thumbnail takes the card ring and the 1.1 lift.
- The whole row sits on a raised-slate plate: 32 dp inset, 24 dp vertical padding, 26 dp corners concentric with the ring. The ring stays at least 10 dp inside the plate.
- The plate ends at the 48 dp safe edge.

**Scrolling.**
- Column pivot 0.45, so the hero stays whole while its buttons are focused.
- Once the list scrolls, the key art sinks under 92 % ground (300 ms), so rows never sit on unscrimmed art.
- A 64 dp top fade (solid to about 40 dp) dissolves the cut line.
- Back from the list returns to the hero; Back from the hero leaves.
- Returning from the player focuses the Épisode just watched; after Épisode suivant moved on, the last one played, in its Saison. Opened from the hero, focus returns to the primary.

**States.** Loading shows 3 skeleton rows. An error reads « Impossible de charger les Épisodes. » with a focused « Réessayer ». Empty uses « Aucun Épisode disponible. », or « Ce Programme n'est plus en ligne. » for Arte: no « Réessayer », asking again would change nothing; focus is on « Ajouter aux Favoris ».

### Focus targets
Every D-pad target uses `tvClickable`: one focus node and no Material ripple. `focusable()` + `clickable()` made two nodes, so after OK the visible focus was lost and a grey ripple rectangle appeared.

### Search
The keyboard on the left, the results on the right. No system IME, no voice.

**Keyboard.** An in-app grid at 104 dp, 300 dp wide, top aligned with the query (27 + 8 dp).
- Six columns: A–Z, then 0–9 (six rows), then « Espace » and « Effacer », each three columns wide. No accents: search is normalized (case and accents ignored).
- Keys are panel buttons with a centred Body Strong label: 44 dp tall, 8 dp corners, 8 dp apart. Rest: Raised Slate, Paper White label. Focus: white fill, ink label, 1.06 lift.
- OK types the letter (lower case). « Espace » never leads or doubles. « Effacer » deletes one character. The query stops at 40 characters.

**Results column.** From 440 dp (the keyboard plus 36 dp) to the 48 dp safe edge, 472 dp wide. One scrolling grid, top to bottom:
- **Query:** the typed text in Display Compact, Paper White, two lines before the ellipsis. Empty: « Titre du Programme… » in Mist.
- **Chips:** 16 dp below, the Chaîne-group row (« Tout », « TF1 », « France TV », « M6+ », « RMC+ », « Arte », M6+ and RMC+ only with their account); 8 dp below, the Genre row (« Tout », then the 10 Genres in glossary order). Both rows scroll sideways when wider than the column. They are the « Tout voir » chips: one choice per row, selected on OK and never on focus, Raised Slate plus a check when selected. Filters apply before the title fusion, so a Chaîne group keeps its own copy of a Programme another group also lists.
- **Best result:** when the top-ranked result's title equals the query or starts with it (case and accents ignored). A 208 dp 16:9 key art (10 dp corners; the poster cropped when the Chaîne ships no key art), then 20 dp to the right: the title in Rail Title (2 lines), « Chaîne · Genre » in Meta Mist, and with an Épisode in progress, « Épisode · 34 min restantes » in Meta Mist. Below, 16 dp down, panel buttons: « Reprendre » (play icon, resumes at once like the Home « Reprendre ») then « Épisodes » (opens the Programme), or « Épisodes » alone. Otherwise there is no highlight. The best result is not repeated in the grid.
- **Grid:** four 3:4 posters per row (about 103 dp), 20 dp gap, 28 dp between rows, the Home card focus and the shared caption (`PosterCaptionCard`: title in Card Title on 2 lines, « Chaîne · Genre » in Meta Mist). The Chaîne comes from the cached listings, or the Provider that returned the result; it is never guessed.

**When it searches.** From the first character (local search is instant, 150 ms pause between keys). TF1's remote search, used only while its Index is not stored, waits for 3 characters. Arte's server is asked from 3 characters, after 1.2 s without a key, for 5 s at most: they never wait for it, and a slow or failed Arte leaves what the cache holds, without a message. Its Programmes join the ranking, those whose title does not hold the query last, except once focus is in the results column: they then go after those on screen, so nothing moves under the focus. An empty query with a chip selected lists the cached Programmes of that filter in the « Tout voir » order (recency, then title), with no best result. An empty query with no chip selected shows the hint. While the next query runs, the previous results stay on screen.

**States.** Body Mist at the top of the grid:
- empty query, no filter: « Tape le titre d'un Programme. »;
- loading: « Chargement… », only after 500 ms, never « Aucun Programme trouvé. »;
- nothing found: « Aucun Programme trouvé. »;
- every Provider failing: « Recherche indisponible. » with « Réessayer » 20 dp below. One Provider failing shows the others' results as they are.

**Focus line.**
- Initial focus: « A ».
- RIGHT from the keyboard's last column (F, L, R, X, 3, 9, « Effacer ») enters the results: on the element focused there last, when the query has not changed since; else the best result's first button; else the first poster; else « Réessayer »; else the selected Chaîne chip.
- LEFT from the first element of a row (first chip of each row, the best result's first button, the first poster of each grid row) returns to the key focused last.
- DOWN: Chaîne chips, Genre chips, best result, grid. From the best result DOWN lands on the first poster; from the first grid row UP lands on the best result. Moves never leave the keyboard by its top, bottom or left edge.
- Back from the results column returns to the key focused last; Back from the keyboard leaves Search.
- Typing scrolls the results back to the top.
- On return from a Programme page or the player: query, chips, results, scroll and the focused element (key, chip, button or poster) are restored. « Reprendre » gone after the Épisode was finished: focus is on « Épisodes ».

### Player
The video owns the screen. Every overlay sits at the bottom over a ground scrim (transparent to 92–94 % ground), inside the 48 dp safe frame, and one Back closes it.
- **Keys with no row button focused (controls hidden or shown).** Left/Right seek 10 s and show the controls, OK plays or pauses, Up/Down show the controls, CC toggles subtitles, MENU opens Options. Once they show, Down enters the control row and Up leaves it. Holding OK plays or pauses once.
- **Touch (mobile).** A tap on the video plays or pauses, after the ~300 ms wait for a double-tap; a swipe or a press held past the long-press timeout is no tap. A double-tap on the left or right half seeks −10 s / +10 s and shows the seek flash: « −10 s » or « +10 s » in Display Compact, Paper White on a ground 60 % pill (24 x 12 dp) on that side, for 600 ms. With Options open, a tap on the video closes it. Under the resume prompt and Épisode suivant, taps on the video do nothing: their buttons take them. Below the scrim's transparent top, the controls panel keeps near misses (titles, clocks, the space beside the buttons) from the video. No gesture shows the controls without pausing: the pause shows them. TalkBack reads the video as one button, « Pause » or « Lecture » by state.
- **Controls.** Programme title in Rail Title, Épisode title in Meta Mist, then the timeline: tabular clocks either side of a 6 dp track with the amber Progression fill (One Amber Rule). Below, panel buttons: −10 s, +10 s, Recommencer, Sous-titres (check or cross: state by shape), Options, starting on the safe edge under the title and timeline, 12 dp apart. No button has focus when they appear: all rest in raised slate, no lift, and OK plays or pauses; Down focuses « −10 s ». They hide 5 s after the last key while playing and stay while paused.
  Mobile: the timeline takes a drag (fill, left clock and a time bubble follow the finger; one seek on release) and a tap (seeks there); its touch area is 48 dp in physical size. The box timeline is display only. The thumb is a 16 dp amber disc, no ring: the head of the Progression fill (One Amber Rule), never lifted. The bubble is the position in Meta tnum, Paper White on a Raised Slate pill (12 x 4 dp), 8 dp above the thumb, centred on it but held within the bar's span, so inside the safe frame at both ends; it shows only while a drag holds. The touch area covers the 14 dp and 16 dp gaps above and below the timeline as far as it reaches, never the buttons. A drag holds the controls; its release restarts the 5 s.
- **Back arrow (mobile).** With the controls, while the Flux resolves (over the loading ring) and on the error panel, top left inside the safe frame: the rail's back arrow at the rail item size, Paper White on a ground 60 % circle (the seek flash backing), one tap leaves, no pressed state. Never over Options, the resume prompt or Épisode suivant; absent on the box.
- **« Réduire la vidéo » (mobile).** Faces the back arrow, top right, at the same size on the same circle: a small window in a screen (Material picture in picture). It comes and goes with the controls; upright, it stays on the framed video. See « PiP window ».
- **Centre glyph.** While paused (not at the end, no resume prompt, Épisode suivant or Options), a pause glyph stays centred; on resume a play glyph fades out in ~600 ms. It replaces the loading ring while paused. A call holding playback silent reads paused. The glyph is Paper White at the ring's 48 dp on an 80 dp ground 60 % disc (the seek flash backing), clear of the controls panel; the pause glyph appears at once, the play glyph starts opaque and fades on FastOutSlowIn, no scale, no bounce; the pause glyph or the ring taking the centre ends the fade at once. Decorative: no label, no pointer input (taps reach the video), under the overlays and the back arrow. Box and mobile alike.
- **Options panel.** Takes the controls' place. Title « Options », then one row per setting (Audio, Sous-titres, Taille du texte and Fond du texte when the Flux has subtitles, Qualité, Vitesse): label in Body Strong Mist on a 180 dp column, choices as panel buttons with a check on the selected one. Rows come only from the tracks the player has; a row with nothing to choose is left out. Initial focus is the selected choice of the first row.
  - **Track names.** « Français », « Version originale », « Audiodescription » and « Malentendants » name the kinds. Any other track is its language, in French with a capital, then in brackets what sets it apart: « Allemand », « Allemand (malentendants) », « Anglais (VO) », from its role or from the playlist's label. The playlist's own label shows only when the language is unknown. Two tracks never read the same: the second takes a number (« Portugais 2 »).
  - **Never listed.** Forced subtitles, which show by themselves in the language of the audio when subtitles are off, and Arte's « confort audio », unless it is the only track of its language.
  - **Foreign subtitles only.** None comes on by itself: the Sous-titres button shows its cross and « Désactivés » its check. Pressing the button shows the first one, pressing again hides it; neither is remembered. A chosen language carries the check like any other choice.
- **Captions.** While controls or Options are shown, the caption layer lifts (34 % and 62 % of its height) so no cue sits under an overlay.
- **Resume prompt, Épisode suivant, error.** Slate panels with panel buttons, bottom left for the prompt and bottom right for Épisode suivant. The error reuses Display Compact with a focused « Réessayer ».
- **Épisode suivant.** A 420 dp panel shown over the last 10 s of the video while it keeps playing underneath (no credit markers exist in the listings): « Épisode suivant » in Rail Title, the numbering in Meta Mist (« Saison 3 · Épisode 1 », only the numbers the Chaîne gives), the title in Body (2 lines), then « Lecture dans N s » in Meta Mist, counting the time left in the video (it holds while paused). Panel buttons « Lire maintenant » (play icon, initial focus) and « Annuler ». The controls and Options make way while it shows.
  - **Next:** the following Épisode of the numbered Saison in number order (Chaînes list the newest first), else the first Épisode of the next Saison number. Its Épisodes load while the current one plays, so the panel never waits. None after the last Saison, and none for an unnumbered magazine Saison.
  - **At 0** (the end of the video) or on « Lire maintenant », the next Épisode plays in the same player entry, and the one just left reads watched.
  - **« Annuler » or Back** hides the panel and lets the Épisode finish; its end then leaves the player for the screen that opened it (the Programme page, on the Épisode just watched). The same happens at the end of an Épisode with no next one.
  - **Seeking** back before the last 10 s hides the panel and forgets « Annuler »; a resume or a seek landing inside them shows it at once.
- **Loading.** One indicator everywhere a Flux loads: a 48 dp Paper White ring (4 dp stroke), centred, no text, shown only after 500 ms so quick loads never flash. It covers the Flux resolution on ground and buffering over the video, except while paused: the pause glyph holds the centre then, or nothing under Options or Épisode suivant (a paused viewer is not waiting).
- **Playback error.** The first error re-resolves the Flux silently and resumes at the last position, at the same speed; a second one with less than 30 s of playback in all since shows « Flux indisponible » / « La lecture s'est interrompue. » with « Réessayer », which resumes there. A network cut does not count: it is caught up silently while the video goes on. During a pause nothing shows and nothing moves: the Flux is resolved again on resume, where the viewer last moved. « Reprendre / Débuter » stays until it is answered.
- **Without a network (phone and tablet).** The same panel, titled « Pas de réseau »: « Cet Épisode n'est pas téléchargé. », or « L'autorisation de ce Téléchargement est terminée. Il faut du réseau pour la renouveler. ». It tries again by itself once the network is back. A gap under 2 s, as between Wi-Fi and mobile data, is not told. « Téléchargements » sits beside « Réessayer », which is the white one. Épisode suivant comes only when its file is here; else the player closes at the end. The Saison under the framed video carries the download marks of the Programme page.
- **Focus holder.** The idle focus target is a sibling of the overlays, never their parent: Compose maps Back to a focus exit, and a focusable parent swallows the first press.

### PiP window
Phone and tablet only: the player goes on in the system's small window over the other apps (issue #59). The app has one activity, so the window is the whole app: no browsing Replaybox behind it.
- **In.** « Réduire la vidéo », also while paused; or leaving the app while the video plays or loads after it started. Never by itself while paused, under « Reprendre / Débuter », on an error or before the first Flux: the app then pauses as before. Under « Reprendre / Débuter » the button is not there either: the window could not ask. Without the feature on the device, or with Android's own setting off for Replaybox, the button is gone, with no message.
- **Inside.** The video at its own shape and its captions, nothing over them: no controls, title, centre glyph or Épisode suivant. Only the loading ring comes back while it waits. Captions keep their share of the picture, never under 12 dp.
- **Buttons.** Drawn by Android on a tap: −10 s, play or pause, +10 s. Greyed while a Flux is on its way.
- **Failure.** « Flux indisponible » alone, centred, in Body Strong on the ground, and one button, « Réessayer ». The whole panel is there once back in the app.
- **Direct.** « Revenir au direct » (Material sensors) in place of +10 s, greyed at live; no zapping. No banner. « Connexion perdue » when the network is the cause, and it still comes back by itself. Closed by its cross, the Direct stops; the app opens again at live on the same Chaîne.
- **Épisode suivant** plays without its panel; one already started resumes where it was, unasked. « Annuler » pressed before still counts. With none, the window closes and the app waits on the screen that opened the Épisode.
- **Out.** Back in the app at the same place, Options closed. With the system rotation on, the player follows how the phone is held; under a rotation lock it is as it was left, « Plein écran » included. Closed by its cross, the Épisode waits paused, its Progression saved.

### Media notification
Phone and tablet only: Android's own media card, in the shade and on the lock screen, from the first playback on (issue #60). It is one of the two exceptions to « no system notification », with the download notification below.
- **Épisode.** The Épisode's image, the Programme over the Épisode, the position bar, then −10 s, play or pause, +10 s.
- **Direct.** The Chaîne's logo, the programme over the Chaîne, no position bar, then −10 s, play or pause, and « Revenir au direct » only once late: Android's card has no greyed button.
- **Tap.** The player, where it is.
- **Gone** when the player closes, when the video pauses because the app was left, and when the app is swiped from the recent apps.

### Download notification
Phone and tablet only, while a Téléchargement runs (issue #62): Android asks for it. Silent: the Épisode, its percentage and « Annuler »; a tap opens « Téléchargements ». It leaves with the last Téléchargement: no « Téléchargé », no failure, both are told in the app. Android 13 and later ask the viewer's permission, at the first Téléchargement only; refused, everything still works.

### Direct player
The replay player's world, for a Flux with no beginning and no end: same scrim, safe frame, panel buttons, Options, centre glyph, loading ring and captions. What differs follows.
- **Banner.** On entry and on every zap, on the controls' bottom scrim: the TNT number in Display (tabular), the logo fitted in 72 x 40 dp, then the current programme in Rail Title over « France 2 · L'Épisode » in Meta Mist. The Chaîne is named once, in that line; with no known programme its name takes the title and the line goes. At the end of the row, in Meta Paper White, « En direct » or « En retard de 40 s », « de 12 min », « de 1 h 05 » (from 5 s late). Below, start clock, bar, end clock. It takes no focus, changes at once with each zap, even while the Chaîne before still plays, stays while the Flux loads and leaves 5 s after the last zap once the Chaîne plays, or is found again paused. A first image takes 1 to 7 s on the box: the banner waits for it. A Chaîne missing from the listing has its number and name, without logo. Back with only the banner showing leaves the player.
- **Programme bar.** The 6 dp track of the timeline, never amber: amber is Progression (One Amber Rule) and the Direct has none. Paper White up to the time on screen, half-strength Mist from there to the time on air. Display only on every device: no thumb, no drag.
- **Controls.** The banner's lines stay in place and the row joins them: −10 s, +10 s (late only), Recommencer (only while the programme's start is still in the window, behind the time on screen), Revenir au direct (late only), Sous-titres, Options. The six fit the box's 864 dp only without icons, so just Sous-titres keeps one, its check or cross. No pause button, as in replay: OK or a tap, and the centre glyph. No button has focus when they appear. When the focused button leaves the row (« Revenir au direct » once pressed), focus goes back to no button. They hide 5 s after the last key while playing and stay while paused.
- **Keys, nothing shown.** Up or CH+ is the next Chaîne, Down or CH− the one before, looping; OK pauses and shows the controls; Left goes back 10 s and shows them; Right goes forward 10 s when late, else only shows them; MENU opens Options; CC toggles the subtitles.
- **Keys, controls shown.** Up and Down navigate and never zap: Down enters the row, Up leaves it. CH+ and CH− zap whatever is shown, Options included, and bring the banner back alone.
- **Zapping.** The Flux starts 700 ms after the last zap; the Chaîne before plays on until then, and back on it nothing restarts. A held key steps about three times a second.
- **Digits.** Typing a TNT number opens its Chaîne (issue #102, mockups validated on 2026-12-31). The banner shows it, in place of the controls or over « Flux indisponible », which stays: the number so far in Display, then the logo, programme and bar of the Chaîne it would open.
  - While a second digit may follow, a 20 x 4 dp Mist dash holds its place, so nothing moves when it comes. No hint about OK or Back.
  - A number that opens nothing keeps its place, with one Rail Title line for 5 s: « Pas de Chaîne à ce numéro », or « TF1 demande un compte TF1+ » over « Connecte-le dans Paramètres. » in Meta Mist. What plays goes on.
  - On Home and « Direct », the same banner at the bottom of the screen, over the rows: there the ground is opaque from 32 % of its height, or the cards' titles would show through. The focus does not move.
  - OK opens the number at once, Back clears it, any other key clears it and does its usual action. Options open, digits do nothing. In the framed (upright) player they work and show nothing.
- **Touch (mobile).** As in replay (tap, double-tap, back arrow), plus a vertical swipe on the video: up for the next Chaîne, down for the one before. At least 72 dp, twice as vertical as sideways, and not begun within 40 dp of the top or bottom edge, where the system bars answer. TalkBack has « Chaîne suivante » and « Chaîne précédente » as actions of the video.
- **Options.** The replay panel without Vitesse. When the programme on screen is safely matched with the replay (SPEC « Du Direct au replay »), a first row « Ce programme » comes above Audio (issue #110, mockups validated on 2026-12-31).
  - « Ajouter aux Favoris » as soon as the Programme is known, « Marquer comme vu » when the Épisode is too. Once done, « Retirer des Favoris » and « Marquer comme non vu » take their place under the same focus.
  - Under them, 6 dp below, one Meta Mist line names the target: « Un si grand soleil · Épisode du mardi 29 décembre 2026 ». Late, it is the programme on screen, not the one on air.
  - An Épisode not in replay yet: the button turns to « Annuler le marquage » and the line to « L'Épisode sera marqué comme vu à son arrivée en replay. ».
  - The row has the panel's initial focus. Nothing matched: no row, no message, and the focus starts on Audio as before.
- **Captions.** They lift 22 % of their height over the banner, 34 % over the controls, 62 % over Options, 70 % when « Ce programme » tops them.
- **Flux indisponible.** The replay panel, titled with the Chaîne; its line adds « Haut et Bas changent de Chaîne. » (mobile: « Balaie vers le haut ou le bas pour changer de Chaîne. »). « Réessayer » has the focus; Up, Down, CH+, CH− and the swipe still zap. It replaces the controls and Options: one Back leaves the player.
- **Connexion perdue.** The same panel when the network is the cause: « Connexion perdue » in place of « Flux indisponible », then « Le Direct reprend dès que le réseau revient. ». After 10 minutes of attempts it promises nothing more: « Appuie sur « Réessayer » quand le réseau est revenu. ». The line on changing Chaîne follows when the device still has a network, since one broadcaster alone may be out of reach; without one another Chaîne would not help, but the keys still zap. The Direct asks again by itself behind it (SPEC « Lecteur du Direct »): the panel and the focus on « Réessayer » do not move, no loading ring shows, and the first image replaces it, with the banner (paused: with the controls).
- **Pause longer than the window.** Playback resumes at the oldest point still there, with no message: the banner's « En retard de… » says where.

### Moved screen
com.replaybox once the new package is installed: the only screen of the old app. Laid out like « Qui regarde ? »: Night Ground over the whole screen, centred. « Replaybox a déménagé » in Display; 14 dp below, one Body Mist line within 720 dp: « Tes Profils, ta Progression et tes comptes sont dans la nouvelle Replaybox. »; 28 dp below, two panel buttons 12 dp apart: « Ouvrir la nouvelle Replaybox » (initial focus) and « Désinstaller celle-ci ». When no system screen takes the uninstall request, the Mist line reads « Désinstalle-la depuis les réglages d'Android, dans Applications. ». Focus never leaves the two buttons. Back leaves the app. No amber: nothing here is Progression or navigation.

### Failure states
A failure is never shown as an empty result, and every error screen has one focused way out. The complete list:
- **Catalogue (Home).** With a cache, Home keeps its rails and shows the dated stale notice (« Catalogue du 05/11 · TF1 injoignable »), and a refresh nobody asked for leaves the focus where it is. Empty after a refresh where every Chaîne failed (Arte, asked last, is not waited for): « Catalogue indisponible. Vérifie la connexion. » with a focused « Réessayer », and « En direct » below when Chaînes are known.
- **Search.** Every Provider failing: « Recherche indisponible. » with « Réessayer » (RIGHT from the keyboard reaches it). One Provider failing: the others' results as they are, no message.
- **Programme page.** « Impossible de charger les Épisodes. » with a focused « Réessayer »; « Aucun Épisode disponible. » when the list is empty (« Ce Programme n'est plus en ligne. » for Arte), without « Réessayer ».
- **Genres / Tout voir.** Read from the cache only, so no network error: an empty Genre or filter reads « Aucun Programme dans ce Genre. ». A cover that fails to load leaves the text tile, with no message.
- **Direct.** No Chaîne kept on the device and none answered: « Direct indisponible. Vérifie la connexion. » with a focused « Réessayer »; Home shows no « En direct » row, without a message. A source that fails leaves its Chaînes listed without their programme.
- **Player.** The Flux resolution error and the second playback error with less than 30 s of playback in all since the first use one panel: title « Flux indisponible » in Display Compact, one Body Mist line, a focused « Réessayer ». The line names the cause when it is known: « TF1 exige désormais un compte connecté… » / « M6+ exige un compte connecté… » (both point to Paramètres), « Ce contenu reste indisponible avec ce compte (droits TF1 ou zone). », « Ce contenu est bloqué dans ta zone. », « Cet Épisode n'est pas encore en ligne. », « Cet Épisode n'est plus en ligne. », « Déconseillé aux moins de 16 ans : disponible de 22 h à 6 h. », « La lecture s'est interrompue. », else « Impossible de résoudre le Flux pour cet Épisode. ».
- **Direct player.** The same panel and the same « Réessayer », with how to change Chaîne. Causes: « TF1+ exige un compte connecté pour cette Chaîne… » (points to Paramètres), « Cette Chaîne reste indisponible avec ce compte (droits TF1 ou zone). », « Ce contenu est bloqué dans ta zone. », « La lecture s'est interrompue. », else « Cette Chaîne ne répond pas pour l'instant. ». The panel comes at the second failure with less than 30 s of playback in all since the first; out of the window, at the third. A Flux that fails during a pause says nothing: it is resolved again on resume, where the viewer last moved. A network failure reads « Connexion perdue » / « Le Direct reprend dès que le réseau revient. » instead (« Appuie sur « Réessayer » quand le réseau est revenu. » once the automatic attempts are over), at once when the device has no network.
- **Account form.** One Body Soft Coral line in French: wrong e-mail or password, account locked, connection refused (with the code), service not answering, no network.
- **À propos.** « Impossible de vérifier les mises à jour. Vérifie la connexion. »; the button stays focused for another try.
- **France TV size guard.** A response over its byte limit fails as a normal Provider error (the screens above), never as a crash.

### Focus checklist
Every screen's initial focus, Back target and focus on return, checked on the Bbox on 2026-11-07 unless marked « code » (read in the code, not triggered on the box: the player overlays below need a Flux error, a saved position to risk, or the last 10 s of an Épisode).

| Screen | Initial focus | Back | Focus on return |
|---|---|---|---|
| Home | Billboard primary (« Reprendre » / « Lecture »), else the first card | Scrolled down: back to the top; at the top: « Quitter Replaybox ? » | The card or button that opened the next screen; if an edge cut its rail, the rail scrolls fully into view, its top at the list's 16 % pivot or higher to stay whole, once any focus scroll has ended, and only if the focus is still on that card (code) |
| Home, « En direct » row (code) | Entering it: the last Chaîne watched, else the first; then the card focused last | As Home | From the live player: the Chaîne it played last, else the card that opened it |
| Direct (code) | The last Chaîne watched, else the first; « Réessayer » when unavailable | Home | The Chaîne the live player played last, else the card that opened it |
| Nav rail | Current destination (entering it) | As Home (on Home); elsewhere on mobile, the screen's own Back | — |
| Genres | First tile (Séries) | Home | The tile that opened the grid |
| Tout voir | First poster (selected chip when empty) | Genres page (tile) or Home (« Tout voir » card) | The poster, filter and scroll |
| Programme page | Primary button | From the list: the hero; from the hero: leaves | The Épisode just watched |
| Épisode row dialog | « Annuler » | Closes, focus on the row | — |
| À suivre card dialog | « Annuler » | Closes, focus on the card | Billboard after the card leaves |
| Exit dialog | « Annuler » | Closes, focus back where it was | — |
| Player controls (code) | No button (OK plays or pauses; Down: « −10 s ») | Hides the controls | — |
| Options panel | Selected choice of the first row | Back to the controls | — |
| Resume prompt (code) | « Reprendre » | Leaves the player | — |
| Épisode suivant (code) | « Lire maintenant » | Hides the panel, the Épisode plays on | — |
| Player error (code) | « Réessayer » | Leaves the player | — |
| Direct, banner or nothing shown (code) | No button (OK pauses; Up/Down zap) | Leaves the player | Same Chaîne, at live, after Home or standby |
| Direct controls (code) | No button (OK plays or pauses; Down: « −10 s ») | Hides the controls | — |
| Direct Options (code) | « Ajouter aux Favoris » (or « Retirer des Favoris »); without that row, the selected choice of the first one | Back to the controls | — |
| Direct error (code) | « Réessayer » (Up/Down zap) | Leaves the player | — |
| Search | Key « A » | From the results: last key; from the keyboard: leaves | Query, filters, scroll and the focused key or poster |
| Paramètres | First row (Sous-titres) | Home | The row that opened the page |
| « Qui regarde ? » | The Profil just created, else the current Profil | Cold start: « Quitter Replaybox ? »; from the rail: closes, Profil unchanged | Back from « Nouveau Profil »: « + » |
| Rail avatar | — (rail entry stays on the current destination) | As the rail | After the picker closes: Home's remembered card; after a pick: the new Profil's billboard |
| Profils page | First Profil row | Paramètres, on « Profils » | The row renamed or created; after a delete the Profil row below, else the one above (« Ajouter un Profil » does not count) |
| Name entry | Key « A » | Leaves without saving (picker on « + », or the Profils page) | — |
| Delete confirm | « Annuler » | Closes, focus on the row | The Profil row below the deleted one, else the one above |
| Sous-titres | Saved size | Paramètres | — |
| Direct (Paramètres) | Saved choice | Paramètres, on « Direct » | The row just opened |
| Ma région, Mon territoire | Saved choice | Direct (Paramètres), on the row of that page; OK saves and does the same | — |
| Synchronisation | First button: « Se connecter avec Google », « Synchroniser maintenant » or « Se reconnecter »; none without Play services | Paramètres, on « Synchronisation » | Back from the account picker: the page's first button for its new state |
| Clear confirm (code) | « Annuler » | Closes, focus on « Effacer les données synchronisées » | « Effacer les données synchronisées » |
| Provider page | « Se connecter » | Paramètres | — |
| À propos | The single button | Paramètres | — |
| Moved screen (com.replaybox, code) | « Ouvrir la nouvelle Replaybox » | Leaves the app | — |


### Paramètres
Verified on the Bbox (2026-11-07). One list, one level of pages; Back from a page lands on the row that opened it.

**List.** Title « Paramètres » in Display Compact at 104 dp, then 600 dp rows, 12 dp apart, in this order: « Sous-titres », « Direct », « Profils », « Synchronisation », the Providers (TF1+, France TV, M6+, RMC+, Arte), then « À propos ». Five 72 dp rows end on the 27 dp bottom safe edge, so the ten rows scroll, on the box too: focus brings each row into view, and each row keeps half the gap above and below inside its focus target so the ring never touches the edge.
- **Row:** slate-surface plate with 10 dp corners, 24 x 12 dp padding. Title in Rail Title, one summary line in Meta Mist (ellipsis after one line). Provider rows end with the Santé badge, 16 dp after the text.
- **Focus:** raised-slate plate plus the white ring 3 dp outside (`focusRing`), no scale, since rows are wide.
- **Summaries:** « Grand · fond semi-opaque » for « Sous-titres »; « « Vu » à la main » or « « Vu » automatique » for « Direct »; « <Profil actuel> · 3 Profils » for « Profils »; « Désactivée », the Google e-mail (« Activée » without one), « <e-mail> · en pause », « Indisponible sur cet appareil », or in Soft Coral « Reconnexion nécessaire » / « <e-mail> · à vérifier » (a problem the user must act on; offline is not one) for « Synchronisation »; « Connecté : <e-mail> », « Non connecté » or « Sans compte » for a Provider; « Version 0.4.0 » for « À propos », or « Version 0.4.0 · mise à jour 0.5.0 prête » once one is downloaded.
- **Initial focus:** the first row; after Back, the row that opened the page.

**Sous-titres.** Title in Display Compact, a 400 x 225 dp preview (10 dp corners), then two choice rows 14 dp apart: « Taille du texte » (Normal, Grand, Très grand) and « Fond du texte » (Contour, Semi-opaque, Opaque). Each row is a 180 dp Body Strong Mist label plus panel buttons; the saved choice carries a check, never colour alone. Initial focus: the saved size.
- **Preview:** the player's own Media3 SubtitleView over the key art of the latest Épisode in progress (a slate gradient without one), showing a two-line cue. It follows the focused choice; OK saves at once and the player follows live, even mid-Épisode.
- **Values:** text 5.33 %, 6.66 % and 8 % of the video height (Media3 default, x1.25, x1.5); band Night Ground at 70 % or 100 %; Contour draws a Night Ground outline with no band. Text is Paper White. Default: Grand on a semi-opaque band.
- **Override:** the setting replaces the system caption style and the colours and font sizes embedded in the cues (`setApplyEmbeddedStyles(false)`), so every Provider looks alike; cue positions are kept. Arte places its cues on the last lines of the picture, so its caption area ends on the bottom safe edge (5 %) and the text keeps its size.

**Direct.** (Issue #110.) Title in Display Compact, one choice row like those of « Sous-titres »: « Marquer comme vu », « À la main » (default) and « Automatique », the saved one with a check and the initial focus. Below, in Body Mist, 720 dp wide at most: « En automatique, un Épisode passe en « Vu » quand tu en as suivi 80 % en Direct. Les pauses ne comptent pas. », then « Ce choix vaut pour le Profil <nom>, sur cet appareil. ». Phone and tablet say « Les pauses et le son écran éteint ne comptent pas. » and add « Un Épisode vu efface son Téléchargement. ». Automatic marking shows no message in the player. 20 dp below, two rows (600 dp, as in the list): « Ma région » with « France 3 Bretagne » or « Aucune », « Mon territoire » with « Mayotte La 1ère » or « Aucun »; then in Body Mist « Ces deux choix suivent le Profil <nom> sur tes appareils synchronisés. ».

**Ma région, Mon territoire.** (Issue #116, mockups validated on 2026-12-31.) Title in Display Compact, « Sa Chaîne s'affiche après France 3, son replay dans Genres et Recherche. » in Body Mist, then panel buttons in a grid of three equal columns, 808 dp wide, 12 dp apart, labels left-aligned with a 16 dp inset: « Aucune », then the short names in alphabetical order, read from left to right. The saved one carries a check and the initial focus. OK saves and goes back. The page scrolls. In portrait: one column of 48 dp buttons, 8 dp apart. « Mon territoire » is the same page with « Aucun », nine names and « Sa Chaîne s'affiche en dernier, si France TV la diffuse là où tu es. Son replay, dans Genres et Recherche, reste accessible. ».

**Santé badge.** A 12 dp dot plus a Body Strong label, never color alone: filled Paper White « Fonctionne », filled Soft Coral « En panne », hollow Mist ring « État inconnu ». Shown in Paramètres only (list and Provider page), never on Home.

**Provider page.** Title (the Provider name) in Display Compact, the Santé badge 12 dp below, then two Body Mist lines in a 720 dp column: « Vérification de cette nuit : … » and « Sur cette box : … », dated « le 07/11 à 21:02 ». Then, 28 dp below, the account form when the Provider needs one. The page scrolls when the form and the keyboard need room.

**Account form.** Rail Title « Connexion <Provider> », the account state in Body Strong, a Meta Mist hint, two 540 x 52 dp fields (raised slate, 8 dp corners, ring on focus), then panel buttons « Se connecter » and, when signed in, « Se déconnecter ». The initial focus is « Se connecter », never a field, so reading the Santé does not raise the keyboard. UP/DOWN leave a field instead of moving its cursor. Errors read in Body Soft Coral, in French; the English exception text stays in the logs and the Santé line.

**Synchronisation.** Laid out like a Provider page: title in Display Compact, then a 720 dp text column (lines 8 dp apart), then panel buttons 24 dp below, 12 dp apart. It never shows a system notification: its alerts live on this page, on the Paramètres row summary and in the Home sync notice (Status line and chips).
- *Signed out:* « Retrouve tes Profils… » in Body Paper White, the first-connection line (nothing is erased) in Body Mist, the privacy line (hidden Drive folder, TF1+, M6+ and RMC+ accounts stay on the device) in Meta Mist, then « Se connecter avec Google », the initial focus. It opens the Play services account picker, box included; backing out of it, or a re-authentication Google ends there, reads « La connexion n'a pas abouti. », with where to re-enter the account password (Android settings, Comptes), in Body Mist. The answer reaches the page even if it was left or recreated meanwhile. A build Google doesn't know, or the Drive API off, reads « Replaybox n'est pas encore configurée chez Google… » in Soft Coral.
- *Signed in:* « Compte : <e-mail> » in Body Strong, the problem in Body Soft Coral when there is one, then the « when » line in Body Mist (« Synchronisé à l'instant. », « Synchronisé il y a 5 minutes. », « … il y a 3 heures. », « Synchronisé le 07/11 à 21:02. », « Synchronisation en cours… », « Première Synchro en cours… », « Pas encore synchronisé. », or the pause line after a clear). Buttons « Synchroniser maintenant » (initial focus) and « Se déconnecter ». 32 dp below, a Meta Mist line on what clearing does and the panel button « Effacer les données synchronisées ».
- *Clear confirm:* the Options dialog: « Effacer les données synchronisées ? », hint « La copie de ton Google Drive est supprimée. Cet appareil garde ses données. », « Annuler » (initial focus) and « Effacer » in one row. Focus returns to « Effacer les données synchronisées ».
- *Reconnection needed:* the account line, « Google demande de te reconnecter… » in Body Soft Coral, « Se reconnecter » (initial focus) and « Se déconnecter ».
- *No Play services:* one Body Mist line giving the reason, no button; Back leaves.
- While an action runs, « Chargement… » in Body Mist under the text; a second press does nothing.

**À propos.** Title in Display Compact, the logo (see Logo), « Version X.Y.Z » in Body Strong, one status line in Body Mist, then one panel button, which is the initial focus:
- « Rechercher une mise à jour » runs the GitHub check; the status reads « Recherche en cours… », then « Tu as la dernière version. » or « Impossible de vérifier les mises à jour. Vérifie la connexion. ».
- Once a newer APK is downloaded, the status reads « La version X.Y.Z est prête à être installée. » and the button becomes « Installer ».
The Home update chip stays; « À propos » is where to look when it is not shown.

### Profils
A Profil carries its Progression, pins, « À suivre » dismissals and subtitle and audio settings (CONTEXT.md). Five at most on this device.

**Avatar.** One component everywhere (`ProfileAvatar`): the first letter of the name, upper case, in Paper White, centred on the Profil's plate (see Colors, Avatar). Square with the card corners (10 dp) at 120 dp (picker, name entry preview; letter in Display) and 48 dp (Profils rows; letter in Rail Title); round at the rail item size in the nav rail (letter in Rail Title). Decorative for TalkBack: the name is always written beside it, and the rail avatar speaks « <nom>, changer de Profil » as one button. The « + » plate is the same square in Raised Slate with a Mist plus glyph (48 dp in 120, 24 dp in 48); on a focused row, itself Raised Slate, the plate steps down to Slate Surface.

**« Qui regarde ? » (picker).** Night Ground over the whole screen; focus never leaves it and taps never fall through.
- « Qui regarde ? » in Display, centred; 28 dp below, one centred row of 120 dp avatars 20 dp apart, each with its name 14 dp below in Card Title (Mist at rest, Paper White on focus, centred, 2 lines); then the « + » tile (label « Ajouter ») while fewer than 5 Profils exist; 28 dp below, the panel button « Gérer les Profils » (Paramètres > Profils). Six tiles need 820 dp: on a narrower landscape phone every tile shrinks alike to fit inside the safe margins (the letter stays Display).
- Focus: the card idiom on the avatar, 1.1 lift and the concentric white ring. Initial focus: the Profil just created, else the current Profil.
- Shown once per process start with 2 Profils or more (Home loads underneath and takes no focus until it closes; a recreated activity keeps it as it was), and from the rail avatar (it then replaces the screen, which restores its focus when it comes back). Focus is released only by an action that closes it, so the screen beneath takes it during the fade.
- OK on an avatar: that Profil becomes current and Home starts over for it (at a cold start, the Profil already current just closes the picker on the Home loading underneath), from the top, with the usual initial focus; the picker fades out over 300 ms (instant with animations off).
- « + »: « Nouveau Profil »; after « Enregistrer », back on the picker, focus on the new Profil. Back from it lands on « + », even during the fade (the picker's own Back is off while it fades). No mobile rail on that « Nouveau Profil »: it would lead out of the picker.
- Back: at a cold start, « Quitter Replaybox ? » (focus stays on the avatar; « Annuler » returns to it); from the rail, closes with the Profil unchanged.

**Profils page** (Paramètres > Profils). Title « Profils » in Display Compact, then the Paramètres rows: one per Profil (48 dp avatar, 16 dp gap, the name in Rail Title, « Profil actuel » in Meta Mist under the current one), then « Ajouter un Profil » (the « + » plate). At 5 Profils that row gives way to a Body Mist note: « 5 Profils au plus. Supprime-en un pour en ajouter. ». Scrolls like Paramètres. Opened from Paramètres, focus starts on the first Profil row.
- OK on a Profil row opens the Options dialog: title = the name, « Annuler » (initial focus), « Renommer », « Supprimer » (absent on the last Profil), stacked.
- « Supprimer » asks again: « Supprimer le Profil <nom> ? », hint « Sa Progression, ses épingles et ses réglages seront effacés de cet appareil. », « Annuler » (initial focus) and « Supprimer » in one row. Deleting the current Profil switches this device to « Foyer », else the oldest Profil, and Home starts over for it.

**Name entry** (« Nouveau Profil », « Renommer »).
- Box: the Search keyboard at 104 dp (A–Z, 0–9, six columns) plus two accent rows, « é è ê ë à â » and « ç î ï ô ù - », then « Espace » and « Effacer »: nine rows of 44 dp keys, 8 dp apart, ending above the bottom safe edge. Each word starts with a capital (after a space or a hyphen); a space or hyphen never leads or doubles; 20 characters at most.
- Beside it, 36 dp to the right: the 120 dp avatar preview following the typed name (no letter while empty) and, 20 dp right of it, the name in Display Compact (2 lines); empty, the placeholder in Mist: « Nouveau Profil », or the current name when renaming. 14 dp below, one Body line in Soft Coral (it keeps its height when empty, so nothing jumps): « Le nom ne peut pas être vide. », « Ce nom est déjà pris. » (case, accents and runs of spaces ignored, inner runs of spaces collapse on save; a Sync merge may still bring a duplicate; renaming to the same name writes nothing), or the 5-Profil note. 24 dp below, « Enregistrer ».
- Focus: initial « A »; RIGHT from the last column reaches « Enregistrer », LEFT from it returns to the last key. Back leaves without saving.
- Mobile: the system keyboard in a one-line field (capital per word, no suggestions, « OK » saves) in place of the name text; no D-pad keyboard. It closes on a successful save and stays up on an error; leaving the screen, even at once, never leaves it over the next one.

### Genres
The nav rail's « Genres » destination.
- **Layout:** title « Genres » in Display Compact at 104 dp, then 28 dp below, the 10 canonical Genres in glossary order (Séries, Films, Policier & Thriller, Comédie / Drame, Documentaire, Jeunesse, Divertissement / Sport & Info, Concerts & Spectacles), four tiles a row, 20 dp apart, from 104 dp to the 48 dp safe edge (187 x 120 dp each). The last row holds two tiles of the same size, left aligned. « Policier & Thriller » and « Concerts & Spectacles » take two lines. Laid out from the code, not checked on the box yet (2026-12-22).
- **Tile:** Raised Slate plate with 10 dp corners, the Genre name in Rail Title, Paper White, bottom left with a 20 x 16 dp inset. No count. A Genre with no imaged Programme left keeps this plain text tile.
- **Cover:** the key art (backdrop, else poster) of the first Programme of its « Tout voir » grid on the « Tout » chip with key art or a poster (the grid may draw it as a title plate), skipping a Programme an earlier tile already shows, from the cache only. A Programme fronts one tile only: tiles resolve in glossary order and skip a Programme an earlier tile shows (the same title on two Chaînes is one Programme) or a picture an earlier tile shows (two Programmes sharing one image). It fills the plate under `ContentScale.Crop`. A landscape image (backdrop) stays centred. A portrait image (poster) is held high (vertical bias −0.6), on the faces and above the title block posters carry at the bottom.
- **Cover scrim:** one ground gradient, top to bottom, keyed to the measured top of the name: transparent at the top edge, ground 35 % at 32 dp above the name, ground 92 % at 8 dp above it, ground 100 % at the bottom edge. The art reads in the upper part; the name sits on 92 % ground or more on one or two lines and at any font scale (The Contrast Floor Rule). No horizontal scrim, since a name can span the tile width. No shadow.
- **Cover arrival:** the art crossfades in over 200 ms and its scrim fades in with it, drawn only once the image has loaded. A pending or failed cover therefore leaves the plain text tile, never a darkened empty plate. A cover already in memory (Back from a grid, a new visit) shows at once with its scrim. Covers never delay the initial focus or move a tile. Each visit reads the covers from the cache as it stands; the catalogue refresh runs while Home is on screen, so new covers show on the next visit.
- **Focus:** the card idiom, a 1.1 lift plus the concentric white ring 3 dp outside. The plate, cover and scrim do not change.
- **OK** opens the « Tout voir » grid of that Genre.
- **Focus line:** initial focus is the first tile (Séries) on each entry from the rail; Back goes to Home, on the card that had focus; on return from a grid, focus is on the tile that opened it.

### Tout voir
The grid of one Genre, opened from a Genres tile or from the « Tout voir » card of a Home rail.
- **Header:** the Genre name in Display Compact at 104 dp, then one row of Chaîne-group chips 16 dp below, 12 dp apart: « Tout », « TF1 », « France TV », « M6+ », « RMC+ », « Arte ». A group shows only when one of its Chaînes is listed, so « M6+ » and « RMC+ » appear only with their account. The header scrolls away with the grid.
- **Chips:** single choice, selected on OK, never on focus, so crossing the row reloads nothing (like the Saison pills). Selected: Raised Slate plus a 20 dp check before the label, never colour alone. Focused: white fill, ink label, 1.06 lift. Other: Mist label, no fill. 40 dp tall, 20 dp horizontal padding, Body Strong.
- **Grid:** six 3:4 posters per row, 20 dp gap, 28 dp between rows, between 104 dp and the 48 dp safe edge, with the Home card focus. Each poster has the Search caption: the title in Card Title (2 lines), then « Chaîne · Genre » in Meta Mist. One shared component (`PosterCaptionCard`) draws this grid and the Search grid (four per row there).
- **Content:** every Programme of the Genre on every listed Chaîne of every Provider, from the cached listings only (no crawl). France TV shows what its cache holds, Arte its most recent Programmes. The same title on two Chaînes is shown once, inside the selected filter.
- **Order:** most recent first, then title (case- and accent-insensitive). Recency is the latest sign of a new Épisode each Chaîne's own listing gives (`recencyAt`, measured 2026-11-07, SPEC per Provider): M6 dates every Programme by the publication of its latest full Épisode; France TV dates only the Programmes whose Épisode its Chaîne page features (about one in eight); Arte dates a Programme by the day it, or its latest listed Épisode, went online, but gives a collection no date of its own: one listed without any of its Épisodes is undated; TF1 gives no date, only a count of Épisodes aired in the last day or so, so a Programme with such a count is dated to that refresh. The box keeps the latest date it has seen, so a TF1 Programme stays dated by the last refresh that saw it recent. The day a Programme first appeared on the box (`firstSeenAt`) never ranks: on the Bbox a few Programmes listed the day before made almost the whole TF1 Index look new and the grid read alphabetically again (fixed and re-checked 2026-11-07). Only the last 30 days rank, by Paris calendar day (one refresh writes the Chaînes seconds apart, so the exact time is ignored); within a day, and for all older or undated Programmes after them, the title decides. Old M6 dates do not outrank undated France TV and TF1 Programmes: that would bury the Chaînes that date less. On a fresh install the grid opens on the Programmes with an Épisode from the last 30 days, then lists the rest alphabetically. The Home rails keep their own order (first-seen, Chaîne by Chaîne).
- **States:** loading shows two rows of skeleton posters (slate surface, with a caption bar), no spinner. Empty reads « Aucun Programme dans ce Genre. » in Body Mist at 104 dp.
- **Focus line:** initial focus is the first poster (the selected chip when the grid is empty). Back goes to where the grid was opened: the Genres page, on the tile, or Home, on the « Tout voir » card. On return from a Programme page, the filter, scroll and focused poster (or chip) are restored.

### Direct
The nav rail's « Direct » destination: every Chaîne that can be played, no programme grid, no video preview.
- **Layout:** title « Direct » in Display Compact at 104 dp, then 28 dp below, the live cards (see Cards) in number order, the region right after France 3, the territory last, 20 dp apart, 28 dp between rows, from 104 dp to the 48 dp safe edge. Four 187 dp cards per row on the box: its first screen holds two rows, and the Chaînes that are not on the TNT (26 and up) come last. Columns are at least 176 dp wide, so a phone shows more of them.
- **States:** no Chaîne known yet: eight skeleton cards. Nothing after the first answer: « Direct indisponible. Vérifie la connexion. » in Body Mist with a focused « Réessayer » 20 dp below. One Provider down: its Chaînes stay, reading « En direct ».
- **Focus line:** initial focus is the last Chaîne watched by this Profil on this device, else the first. While the first answers come in, the focus follows that target until the viewer presses a key. Back goes to Home. On return from the live player, the Chaîne it played last, wherever zapping led; if none played, the card that opened it. A refresh never moves the focus, unless the focused Chaîne leaves the list; on a phone it never scrolls the grid.

### Téléchargements
Phone and tablet only (issue #62), from the mockups validated on 2026-12-28: what the current Profil downloaded, to watch without a network.
- **Head:** the title « Téléchargements », then in Meta Mist « 6 Épisodes · 2,3 Go · 12 Go libres »: what is on the disk for this Profil, and what is free.
- **Rows:** those of the Programme page: thumbnail, then the Programme in Body Strong, « S4 E16 · Compagnon » in Meta Mist, each on one line, and a line for its state. The ⋮ button at the right end. In portrait 144 x 81 dp thumbnails, 16 dp between rows, under two Rail Titles, « En cours » then « À regarder ». In landscape 208 x 117 dp, 24 dp between rows, in the same order without the titles.
- **State line, Meta Mist:** « 45 % · 600 Mo », « En attente · 780 Mo », « Échec » in Soft Coral, « 660 Mo », « 640 Mo · 34 min restantes », « 760 Mo · Connexion requise » once a TF1+ licence is over, « Téléchargement refusé par M6+ ». The freshness pill follows it, expiry only. The size is an estimate until the file is there.
- **Bars (One Amber Rule):** what comes in is Paper White on the thumbnail; amber stays for the Progression.
- **Tap:** a file plays; on any other row the menu opens. **Menu:** the Épisode, « Capitaine Marleau · 640 Mo », then « Annuler », « Marquer comme vu » (the file then goes) and « Supprimer le Téléchargement ». On a failure the hint says why, and the actions are « Réessayer » and « Supprimer ».
- **Others:** when they have files of their own, a last line, « 1,8 Go de plus pour les autres Profils ».
- **Empty:** « Aucun Téléchargement. » in Body Strong, « Ouvre le menu ⋮ d'un Épisode, puis « Télécharger ». Il se regarde ensuite sans réseau. » in Body Mist, then « 12 Go libres ». No button: there is nothing to do here.
- **On the Programme page:** a 16 dp download icon with « Téléchargé », « 45 % », « En attente » or « Échec », then the time left. In portrait on a line of its own under the date, in landscape at the end of the date's line.

### Portrait (mobile)
Phone and tablet follow the system rotation and its lock; the box never leaves landscape. These rules come from the mockups validated on 2026-12-23 (issue #119), drawn on a 412 x 915 dp window, and from the grilling of 2026-12-24. A window under 600 dp wide and taller than wide takes this layout (`LayoutClass.PORTRAIT`). A wider one, a tablet held upright included, keeps the nav rail; a narrow one wider than tall (split screen, very small phone) keeps the landscape canvas, since a full-width video would leave no room under it. What this section does not change follows the rest of this file.

**Canvas.** Real dp, no canvas scale: the 960 x 540 dp TV canvas does not apply. Margins are 16 dp. The status bar stays visible, its height left free at the top of every screen, except over a full-screen video. Key art bleeds under it; elsewhere the ground holds it, so rows scroll out of sight behind it. A tablet held upright shows it too; in landscape both Android bars stay hidden, as before. Where no bottom bar covers Android's own buttons (the player, a tablet), a ground 92 % band does.

**Type.** One step below the TV sizes, since the screen is in the hand: screen and Programme titles 28/34 sp Bold (two lines, then ellipsis), Rail Title 20/26 sp Medium, Body 16/23 sp, Body Strong 16/22 sp Medium, Meta and Card Title 14/20 sp. The 14 sp floor and the 7:1 contrast floor hold.

**Touch.** Every target is at least 48 x 48 dp, the 40 dp chips included: their touch area is taller than their fill. Touch shows no focus at rest. A keyboard or a D-pad keeps the focus states of the box.

**Buttons.** 48 dp tall, 8 dp corners, 8 to 12 dp apart, sharing the width equally. The primary (« Reprendre », « Lecture ») rests filled in white with its ink label and play icon, on the billboard and the Programme hero only: with no focus to point at it, the fill does. One white button per screen at most; every other button rests in raised slate. Never amber (One Amber Rule).

**Bottom bar.** Replaces the nav rail: Accueil, Direct, Genres, Recherche, Téléchargements, on the slate surface, 72 dp plus the gesture inset. Each item is a 24 dp icon in a 64 x 32 dp pill over its label in Card Title. Selected: raised-slate pill, amber icon, Paper White label. Others: Mist, no pill. A Programme page keeps selected the destination it was opened from. On Paramètres and its pages nothing is lit. Tapping the destination on screen scrolls it back to its top. The bar leaves while the system keyboard is open. « Téléchargements » comes last. Each cell is as wide as its label or its pill, and what is left is shared equally. Where « Téléchargements » does not fit (a 360 dp phone), it reads « Téléchargés », with 56 dp pills and 4 dp at both ends instead of 8; TalkBack still says it whole. The player and « Qui regarde ? » have no bottom bar. A keyboard's focus turns the pill white with an ink icon, lifted 1.06.

**Paramètres and Profil.** Top right on the five destinations, in 48 dp targets: the gear, then the 36 dp avatar (2 Profils or more, as in the nav rail). Over key art the gear sits on a ground 60 % circle. They share the title's line. The Programme page and the player have the back arrow alone, top left, on the same circle. Paramètres, its pages and « Tout voir » have a bare back arrow before their title, and neither gear nor avatar.

**Columns.** Genres: 2 tiles per row. Direct: 2 cards. « Tout voir » and Recherche: 3 posters. 12 dp apart.

**Dialogs.** The buttons always stack, as wide as the panel, « Annuler » first.

**Accueil.** Key art full width, 300 dp tall, under a vertical scrim that ends on the ground. The title, the metadata line, the progress bar with the remaining time, then « Reprendre » and « Épisodes » sit on its lower edge. The billboard keeps the first « À suivre » item: nothing takes the focus, so no card replaces it. A billboard on a Favori has « Épisodes » alone, in slate: white is for playing. Without a Favori either, the title « Accueil » takes the art's place, on the line of the gear and the avatar. The status notices and chips come between the buttons and the first rail, aligned left. Below, the rails: « À suivre » and « En direct » cards 160 dp wide, posters 116 dp, 12 dp apart, 22 dp between rails. The next card peeks at the right edge. The page scrolls as one, art included; the ground then holds the status bar.

**Key art scrim.** Ground 50 % under the status bar, gone at 30 % of the height. Then from 56 dp above the title, whatever its lines: 72 % at the title, 92 % halfway, 100 % at the lower edge. The title keeps 7:1 over a white image.

**Programme page.** Key art 270 dp tall under the same scrim, then title, « Chaîne · Genre », synopsis (3 lines), « Reprendre » and « Retirer des Favoris », and the line that names what the primary plays. Then the Saison pills in one row that scrolls sideways, with the Saison's ⋮ button fixed at its right end. Each Épisode is a 144 x 81 dp thumbnail beside its title and date, with its own ⋮ button, over a synopsis of 2 lines. A watched one says « Vu » with a check, never by its bar alone.

**⋮ button.** Mist icon in a 48 dp target, named for TalkBack (« Options de Compagnon », « Options de la Saison 4 »). On an Épisode it opens the options dialog that MENU or a long press opens; on the Saison, « Marquer la Saison comme vue » or « non vue », with a confirmation (issue #114). One per Épisode row and one for the selected Saison, never on a card.

**Lecteur.** The video at the top, 16:9 at full width, below the status bar, with the back arrow at its top left and « Plein écran » at its bottom right, both on a ground 60 % circle. Below it, always visible: the Programme title in Rail Title, « S4 E16 · Compagnon » in Meta Mist, the timeline between its clocks, then −10 s, +10 s and Recommencer on one row, Sous-titres and Options on the next. No pause button: a tap on the video pauses, as in landscape, and the centre glyph says so. Then the Épisodes of the Saison, the one playing on a raised-slate plate with « En lecture ». The list scrolls under the controls, and the video never leaves the screen; in a window too short for both (under 380 dp below the video), the controls scroll with the list. It opens on the Épisode before the one playing. A tap on another Épisode plays it in place: the one left keeps its Progression, and a started one asks « Reprendre / Débuter ». While the Flux resolves, the controls hold their place at 40 %. Captions are 15 % larger than their share of the picture on a phone, never under 14 dp, and never lift.

**Panels.** « Reprendre / Débuter », Épisode suivant and « Flux indisponible » take the controls' place under the video, the list staying below; what plays is the white button. Options takes the place of the controls and the list: each setting's title over its choices, which scroll sideways, and a cross to close it.

**Tablet held upright.** The same player, full width, its five controls on one row, in the tablet's type; every other screen keeps the nav rail.

**Plein écran.** Turns the player to landscape even when the system rotation is locked, without interrupting playback. The landscape player rules then apply. Back or the arrow returns to portrait first, once no overlay is open; so does standing the phone up again, when the system rotates by itself. Under a rotation lock, only Back and the arrow do. Épisode suivant stays in full screen; with none, the player closes and the app follows the phone again. Landscape reached by turning the phone has no such step: Back leaves the player.

**Lecteur du Direct.** Same frame. The TNT number (28 sp, tabular), the logo and « En direct » or the delay on one line, then the programme, « Chaîne · Épisode », and the programme bar between its hours: Paper White, never amber. The controls follow the rules of the Direct player, two per row. Below, « Chaînes » lists the others in TNT order, the one playing on a raised-slate plate; a tap zaps, with the 700 ms pause of any zap. The vertical swipe on the video still zaps, from anywhere on it: the framed video touches no edge of the screen. The controls keep room for two rows from the start, so the list does not jump when the Flux comes. A failure takes their place and leaves the Chaînes below. « Ajouter aux Favoris » and « Marquer comme vu » (issue #110) make one more row, 16 dp under the controls, since they act on the programme and not on playback. The two share the width by their labels, so that « Marquer comme non vu » holds on a 360 dp phone. The waiting line, « Sera marqué comme vu à son arrivée en replay. », sits 4 dp below in Meta Mist. The row and its line keep their height when empty: a programme that is not matched only leaves more air above « Chaînes ». Options does not repeat them in portrait.

**Recherche.** The title, then a 56 dp raised-slate field that opens the system keyboard, as mobile already does in landscape. Then the two chip rows, which run to both edges of the screen and stay while the keyboard is open, the best result (176 dp key art beside its title and « Épisodes »; with « Reprendre » too, both share the line below), and the grid, three posters per row, 12 dp apart, 20 dp between rows. No button is white here.

**Paramètres, Profils, accounts, Synchro.** The landscape pages in one column: rows and fields as wide as the margins allow, a row's summary on two lines at most, buttons stacked and full width. « Qui regarde ? » has three avatars per row, two rows at most, 20 dp apart; the Moved screen stacks its two buttons.

### Logo and launcher banner
Chosen 2026-11-07 (piste A « Reprise »), verified in the Bbox launcher (« Mes services » row).
- **Symbol:** an amber (Progression Amber) replay arrow, counterclockwise with its gap at the top and its head at the top right, around a Paper White play triangle. The logo is the one sanctioned use of amber outside Progression and the current destination: amber means « reprendre ».
- **Wordmark:** « Replaybox » in Manrope ExtraBold (SIL OFL 1.1), vectorised, Paper White, -0.6 tracking.
- **Banner** (`android:banner`, 320 x 180 dp): Night Ground plate, symbol at left (centre 74,90, radius 30, 8 dp stroke), wordmark from x 124 on a 101 dp baseline.
- **Icon** (`android:icon`, adaptive): Night Ground background, the symbol alone centred in the 66 dp safe zone.
- **Source:** `scripts/logo/make_logo.py` regenerates both vectors from the Manrope variable font (instanced at weight 800); the font itself is not in the repo.
- **In the app:** only on « À propos », 240 x 90 dp (banner cropped top and bottom, pulled 30 dp left so the symbol sits on the 104 dp text column). No splash screen, no logo in the nav rail.

## Do's and Don'ts

### Do:
- **Do** pair every focus state with a non-color cue: scale 1.1 plus the 3 dp ring for cards, scale 1.06 plus the white fill for buttons.
- **Do** keep the gutter equal to the card gap (20 dp) and the row pivot at 0.015, so no previous card shows a sliver.
- **Do** write remaining time in words next to every progress bar.
- **Do** step a long title down to Display Compact on two lines before truncating.
- **Do** show stale data with its date in one Meta line, and use skeleton cards (not a spinner) on cold start.
- **Do** keep text and focusables inside the 48 dp x 27 dp safe frame.
- **Do** run every animation through Compose tweens (200 ms focus, 300 ms backdrop), so the system "Supprimer les animations" setting makes them instant.

### Don't:
- **Don't** use amber for anything but Progression and the current navigation destination.
- **Don't** draw the focus ring over the artwork or the progress bar.
- **Don't** use drop shadows. Use scrims and tonal steps.
- **Don't** use pure black (#000) or text below 14 sp.
- **Don't** put the Chaîne or any label above the title as an eyebrow.
- **Don't** rotate the billboard, autoplay trailers or sound, or reorder rails by algorithm.
- **Don't** stack badges on cards or add a "Zéro pub" claim.
