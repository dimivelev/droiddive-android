# DroidDive — UI Redesign Directions

**Reading this as:** an Android-native utility app for people who want hands-free phone help, with a calm, precise, non-generic instrument language — not a generic AI dashboard.

Three complete visual directions for DroidDive, each mocked on the two highest-signal screens:

1. **Home — Ready** (`5 of 5 ready` state, real checklist labels and `gemini-4-live · voice Zephyr`).
2. **Live overlay** — a floating HUD + ink annotation over a neutral Android Messages screen (`Chat options → Mute notifications`), with the real Mic / Type / Stop controls.

All mocks are **412 × 915 dp Android screens**, rendered at 2.5× (1030 × 2288 px) as standalone PNGs, and inside clean Android phone frames on variant boards.

![DroidDive UI redesign overview](droiddive-ui-variants-overview.png)

## Pick one

| # | Direction | Mood | Palette | Type | Best for | Trade-off |
|---|---|---|---|---|---|---|
| **01** | **Abyssal** — [board](boards/variant-a.png) | Quiet sonar; calm deep-sea instrument | Ink `#070B14`, Deep `#0C1320`, Cyan `#5EE7F7`, Orange `#FF8A4C`, Off-white `#F2F6FF` | Space Grotesk + IBM Plex Mono | Lowest-risk premium evolution; closest to today's dark DroidDive | Still dark-first; cyan remains dominant |
| **02** | **Daybreak** — [board](boards/variant-b.png) | Field Manual; Swiss dive-log clarity in daylight | Paper `#EEF2ED`, Ink `#111820`, Teal `#0E5C63`, Orange `#FF6B35`, Surface `#FAFBF8` | Archivo + IBM Plex Mono | A friendly, confident daylight identity that stands apart from dark AI tools | Bigger leap from today's theme; palette needs discipline across all screens |
| **03** | **Dive Computer** — [board](boards/variant-c.png) | Instrument; dive-watch built for one-job focus | Base `#0C0F10`, Panel `#141919`, Orange `#FF6A2B`, Mint `#9DE8C8`, Off-white `#ECEFE9` | Barlow Condensed + Barlow + IBM Plex Mono | Strongest product-specific personality; echoes dive instruments and gauges | More technical/assertive; mint + orange moves away from cyan |

**My read if you want a recommendation:** **02 Daybreak** differentiates DroidDive most clearly from the sea of dark AI apps while staying calm and highly readable; **01 Abyssal** is the safest premium glow-up of the current dark identity; **03 Dive Computer** is the boldest and most ownable. You can also pick one direction as the base and borrow specific details (for example, Daybreak's editorial checklist or Dive Computer's gauge).

## What changes in each direction

### 01 — Abyssal
- **Home:** the Dive Helmet Droid sits at the center of a large sonar dial that doubles as the readiness gauge; a flat hairline checklist with monospaced `READY` states; one wide cyan **Go Live** pill; no stacked cards or glass.
- **Live overlay:** matte ink HUD with cyan annotation ring, small orange **Tap here** cue, cyan mic control, outlined Type pill, coral-red Stop.
- **Surface cues:** fine grain, thin cyan rings, 26 dp side margins, 52 dp list rows.

### 02 — Daybreak
- **Home:** bold Archivo headline with an orange period; DroidDive mark on an ink seal; printed `05/05 SYSTEMS READY` band; numbered `01–05` ledger checklist; orange **Go Live** block with a crisp ink offset shadow.
- **Live overlay:** ink-header field-note HUD on paper; orange annotation ring with an ink **TAP HERE** tag; teal circular mic, outlined Type button, orange Stop.
- **Surface cues:** cool porcelain grid, subtle paper grain, 1.5 px ink rules, 10 px component radii.

### 03 — Dive Computer
- **Home:** segmented mint 5/5 readiness arcs around the mark with a tick ring and orange index; condensed uppercase **READY WHEN YOU ARE**; square LED checklist rows; safety-orange **GO LIVE** block with 4 px corners.
- **Live overlay:** precision orange double-frame target with a monospaced **TAP HERE** tag; compact instrument-bar HUD with an orange mic, outlined **TYPE** and red **STOP**.
- **Surface cues:** matte charcoal, faint vertical tick texture, square indicators, 20 dp margins, 4 px corners.

## Screen mocks

| Screen | Abyssal | Daybreak | Dive Computer |
|---|---|---|---|
| Home — Ready | [a-home.png](screens/a-home.png) | [b-home.png](screens/b-home.png) | [c-home.png](screens/c-home.png) |
| Live overlay | [a-live.png](screens/a-live.png) | [b-live.png](screens/b-live.png) | [c-live.png](screens/c-live.png) |

## Files

- `droiddive-ui-variants-overview.png` — side-by-side comparison sheet.
- `boards/variant-a.png`, `boards/variant-b.png`, `boards/variant-c.png` — per-direction rationale boards with both phone mockups.
- `screens/*.png` — standalone full-screen mocks.
- `assets/mark.svg` — the real DroidDive standalone mark (from `ic_droiddive_mark.xml`), reused in every mock.
- `assets/fonts/` — OFL webfonts used in the mocks (Space Grotesk, Archivo, Barlow / Barlow Condensed, IBM Plex Mono).
- `mocks/*.html` + `mocks/base.css`, `mocks/fonts.css`, `mocks/board.css` — editable HTML/CSS sources for every screen and board.

## Anti-slop notes

- No purple-blue AI gradients, no glass cards, no ambient blobs, no emoji, no generic stock icon sets.
- One clear accent system per direction (Abyssal: cyan + orange signal; Daybreak: ink/teal + hot orange action; Dive Computer: charcoal + orange + mint status).
- Copy is real and short — no lorem ipsum, no invented metrics; `5 of 5 ready` reflects the five actual setup items.
- Flat structure: rules, spacing and typography carry hierarchy; no boxes inside boxes.
- Every interactive control meets readable size and contrast: primary CTA 58–60 dp tall, HUD actions 42–46 dp, body ≥ 14 dp, labels ≥ 9.5–10 dp uppercase telemetry only.
- Android-native framing and safe areas (punch-hole camera, status bar, gesture pill); HUD and overlay respect the live-session model.
