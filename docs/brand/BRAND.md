# DroidDive — Brand Guide

**v2.0 · 2026-12-17 · Rename: Skydive → DroidDive.** Palette, typography and motifs carry over unchanged; name, mark, package (`dev.droiddive.android`), repo (`droiddive-android`), and internal identifiers (`DroidDivePalette`, `DroidDiveTheme`, `droiddive_prefs`, `droiddive_api_key_v1`) are fully renamed.

## Positioning & voice
DroidDive is the calm, open-source copilot on your phone: speak or type, and a Gemini 4 Live agent sees the screen, answers, points, and acts — no PC, no root. **droid** = friendly, capable; **dive** = focused, calm under pressure, precise guidance. Voice: confident, concise, transparent. Say what it does and does not ("what's on your screen and what you say go to Google Gemini"). Never overclaim — the app runs on the phone, the model does not. Never blame the user; no exclamation marks in errors.

## Logo — "Dive Helmet Droid"
A rounded off-white dive-helmet droid with a wide visor slot, two glowing cyan goggle lenses and goggle-strap ear nubs, nested into a bold orange plunge arrowhead. Its swept tips frame the helmet and its point aims straight down: a friendly droid taking one precise plunge. Three colors, six shapes, no thin lines.
- **Visor:** the slot is a true transparent hole (`evenOdd`) with opaque lenses inset, so the foreground alpha used as `<monochrome>` still reads: helmet ring, two eyes, plunge arrow.
- **App icon:** full color on deep-water sonar.
- **Notification:** flat white silhouette, `ic_stat_droiddive`, 24dp.
- **Standalone mark:** `ic_droiddive_mark` (transparent, no plate) for in-app headers and lockups on dark surfaces.
- **Wordmark:** bold sans "DroidDive" + small letter-spaced "ANDROID" caption.
- **Usage:** clear space ≥ one ear nub; minimum 24dp; never rotate, outline, add gradients/shadows, recolor, or imitate Android robot, OpenAI or Freefall marks.

## Palette (DroidDive continuity)
| Token | Hex | Use |
|---|---|---|
| Ink | #070B14 | background, plate |
| Deep | #0B1220 | surface, cards |
| Cyan | #5EE7F7 | live signal, lenses, primary (light #087E8B) |
| Orange | #FF8A4C | action, plunge arrowhead, thinking (light #BC4D17) |
| Off-white | #F2F6FF | helmet, primary text |
| Haze | #A9B7CC | secondary text, labels |
| Mint / Red | #7EE2B8 / #FF6B6B | success / stop and error (unchanged) |

Source: `DroidDivePalette` and schemes in `Theme.kt` (kept for code compatibility).

## Typography & shapes
System sans. Display 57/45/36sp bold, tracking −1 to −0.6sp; Headline 32/28/24sp bold; Title 22sp bold, 17/15sp semibold; Body 16/24, 15/22, 13/18sp; Labels 15/13/11sp. Shapes 8/10/16/24/32dp; pills 50%.

## Icon specs
- Adaptive layers 108×108; mark inside the 66dp safe circle (x/y ~25–86).
- Background: `#070B14`, three sonar rings on (54,54), depth-horizon arc, four bubbles; flat fills/strokes only, no gradients/clipPath.
- Minimum stroke 2.8 units on the 108 grid, 1.5 on the 24 notification grid.
- `ic_launcher.xml` and `ic_launcher_round.xml` wire background, foreground and `<monochrome>` (foreground alpha).
- Legacy pre-rename notification icon retired; use `ic_stat_droiddive.xml`.

## UI motifs & motion
Pulse/sonar rings radiate cyan from the active point. Target brackets frame the acted-on element; ink is cyan #5EE7F7 + orange #FF8A4C with navy halo, 3dp rounded strokes, 12% fills, labels ≥14sp. Color never stands alone; status colors pair icon and word. Motion: calm, purposeful, interruptible — 150ms in, 200ms out, ripples ≤500ms, instant Stop, no decorative bounce.

## Do / Don't
- Do keep one primary action per screen; Stop stays red and one tap away.
- Do keep disclosures plain and visible.
- Don't use purple AI gradients, glassmorphism, stock robots, or copied marks.
- Don't recolor Stop or use red decoratively.

## Files (W18)
Under `app/src/main/`: `res/drawable/` `ic_launcher_foreground.xml`, `ic_launcher_background.xml`, `ic_stat_droiddive.xml`, `ic_droiddive_mark.xml`; `res/mipmap-anydpi-v26/` `ic_launcher.xml`, `ic_launcher_round.xml`; `ui/theme/Theme.kt` (`DroidDiveTheme`/`DroidDivePalette`). `docs/brand/`: `BRAND.md`, `droiddive-icon-512.png`, `droiddive-icon-preview.png`.
