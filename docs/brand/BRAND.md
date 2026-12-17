# Skydive Android — Brand Guide

**v1.0 · 2026-12-17**

## Positioning & voice
Skydive Android is the calm, open-source copilot on your phone: speak or type, and a Gemini 4 Live agent sees the screen, answers, points, and acts — no PC, no root. Voice: confident, concise, transparent. Say what it does and does not ("what's on your screen and what you say go to Google Gemini"). Never overclaim — the app runs on the phone, the model does not. Never blame the user; no exclamation marks in errors.

## Logo
Three rounded parachute-canopy lobes; suspension lines converge into a target ring and dot, with a small cyan chevron below: "skydive" meets precise guidance.
- **App icon:** white outer lobes, cyan center lobe, orange target, cyan chevron on night navy.
- **Notification:** flat white silhouette (`ic_stat_skydive`, 24dp).
- **Monochrome:** reuses the foreground alpha.
- **Wordmark:** bold sans "Skydive" + small letter-spaced "ANDROID" caption. Clear space ≥ one lobe gap; minimum 24dp. Never rotate, outline, add gradients or shadows, or imply OpenAI, Google, or Freefall endorsement.

## Palette
| Token | Hex | Use |
|---|---|---|
| Cyan | #5EE7F7 | live signal, primary (light #087E8B) |
| Orange | #FF8A4C | action, thinking, target (light #BC4D17) |
| Mint | #7EE2B8 | success, ready (light #116B4E) |
| Red | #FF6B6B | stop, errors (light #BA1A1A) |
| Ink | #070B14 | background |
| Surface | #0B1220, #101A2B, #162238, #1D2B45 | cards, sheets, raised |
| Text | #F2F6FF, #A9B7CC | primary, secondary |
| Outline | #3A4B66, #223047 | borders, dividers |
| Daylight | #F5F8FC, #FFFFFF, #0B1422 | bg, surface, text |

Source: `SkydivePalette` in `Theme.kt`.

## Typography
System sans. Display 57/45/36sp bold, tracking −1 to −0.6sp. Headline 32/28/24sp bold, −0.6 to −0.4sp. Title 22sp bold, 17/15sp semibold. Body 16/24, 15/22, 13/18sp. Labels 15/13/11sp. Shapes 8/10/16/24/32dp; pills 50%.

## Icon specs
- 108×108 viewport; mark inside the 66dp safe circle (x/y 24–84).
- Flat vector paths only: no gradients, clipPath, or bitmaps.
- Minimum stroke 2.8 units (108 grid), 1.5 units (24 notification grid).
- Adaptive icons wire background, foreground, monochrome.

## UI motifs
- **Pulse rings** radiate cyan from the active point; faint rings echo the icon background.
- **Target brackets** frame the acted-on element; annotations prefer UI-tree bounds over estimates.
- **Ink:** cyan #5EE7F7, orange #FF8A4C secondary, navy halo, 3dp rounded strokes, 12% fills, labels ≥14sp; never color alone; status colors pair with icon and word.

## Motion
Calm, purposeful, interruptible: 150ms fade/scale in, 200ms fade out, ripples ≤500ms. No decorative bounce or looping. State changes settle within 200ms; Stop is instant. Respect battery saver.

## Do / Don't
- Do keep one primary action per screen; Stop stays red, one tap away.
- Do keep disclosures plain and visible.
- Don't use purple AI gradients, glassmorphism, stock robots, or OpenAI/Freefall marks.
- Don't recolor Stop or use red decoratively.

## Files
Under `app/src/main/`: `java/dev/skydive/android/ui/theme/Theme.kt`; `res/drawable/ic_launcher_foreground.xml`, `ic_launcher_background.xml`, `ic_stat_skydive.xml`; `res/mipmap-anydpi-v26/ic_launcher.xml`, `ic_launcher_round.xml`. Guide: `docs/brand/BRAND.md`.
