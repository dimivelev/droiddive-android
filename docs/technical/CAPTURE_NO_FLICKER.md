# Flicker-Free Screen Capture Design

Status: implementation-ready (BF-ARCH-1). Verified against Android API 34+ docs and AOSP `AccessibilityService`, `AccessibilityInteractionClient`, `AccessibilityInteractionController`, `AbstractAccessibilityServiceConnection`, `AccessibilityWindowManager`, `AccessibilityServiceInfo`, and `AccessibilitySecurityPolicy`.

## Decision

On API 34+ use `AccessibilityService.takeScreenshotOfWindow` per visible interactive window, exclude own overlays, composite onto a black full-display canvas, and never hide the HUD or ink. On API < 34, missing capability, or required-window failure, fall back to MediaProjection via `OverlayController.withInkHiddenIfNeeded`: HUD stays visible; only non-empty ink is briefly hidden. The HUD is never made `INVISIBLE`/`GONE` by the frame loop, so it cannot flicker on any API level.

## API, capability, XML

- `res/xml/accessibility_service_config.xml`: add `android:canTakeScreenshot="true"`; keep `canRetrieveWindowContent="true"` and `flagRetrieveInteractiveWindows` (required for `getWindows()`).
- `isAvailable()` = service connected && `SDK_INT >= 34` (`UPSIDE_DOWN_CAKE`) && `(service.serviceInfo.capabilities and AccessibilityServiceInfo.CAPABILITY_CAN_TAKE_SCREENSHOT) != 0`.
- Capture call: `service.takeScreenshotOfWindow(window.id, executor, callback)`. `TakeScreenshotCallback.onSuccess(ScreenshotResult)` exposes `getHardwareBuffer()`, `getColorSpace()`, `getTimestamp()`; `onFailure(errorCode)` reports `1` internal, `2` no-access, `3` interval-short, `4` invalid-display, `5` invalid-window, `6` secure-window. Catch `Throwable` around the call too. Display-wide `takeScreenshot` (30+) is unused: it includes overlays (separate global 333 ms limit).
- Capabilities are parsed from XML into `AccessibilityServiceInfo`; they are not runtime-settable (`setServiceInfo` changes only events/feedback/flags/timeout/packages). In `onServiceConnected()`, mutate the existing `serviceInfo` object (as today) so capabilities survive. AOSP reparses XML and rebinds after package update (`onPackageUpdateFinished`), but some OEMs keep a stale/off binding until the user toggles accessibility; the app cannot re-enable itself. Missing capability or `ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS` ⇒ fallback, plus Settings/Home hint: “On Android 14+, re-enable DroidDive Accessibility after updating the app for flicker-free capture.”

## Window selection, ordering, coordinates

Use full-display pixels from `WindowManager.currentWindowMetrics.bounds` (real-display fallback), matching tap/UiTree geometry. `service.windows` returns only interactive windows on the default display, ordered descending by layer (top first). Include `TYPE_APPLICATION`, `TYPE_INPUT_METHOD`, `TYPE_SYSTEM`. Skip `TYPE_ACCESSIBILITY_OVERLAY`, `TYPE_MAGNIFICATION_OVERLAY`, `TYPE_SPLIT_SCREEN_DIVIDER`, `TYPE_WINDOW_CONTROL`, other displays, invalid IDs, and empty bounds.

Own overlays: HUD/ink are `TYPE_APPLICATION_OVERLAY`, reported by AOSP as `TYPE_SYSTEM`, so type filtering is insufficient. Skip any window whose root package equals `context.packageName` (recycle root) or title is `DroidDive HUD`/`DroidDive Ink`. Skipping all own-package windows sends DroidDive's own foreground activity to fallback; acceptable.

Sort captured windows by `layer` ascending (greater layer = on top) with stable tie-break; never iterate `windows` top-first. Split-screen app windows both draw at their bounds; IME and status/nav bars draw above according to layer.

`CaptureGeometry.scaledSize(fullW, fullH, maxLongSide)`: clamp `maxLongSide` to 512..1280, `scale = min(1.0, maxLongSide / max(fullW, fullH))`, `outW = max(1, round(fullW*scale))`, `outH = max(1, round(fullH*scale))`. `windowDestRect`: map `[left,top,right,bottom]` through `outW/fullW` and `outH/fullH`, round, clamp to canvas; empty if `r<=l || b<=t`. The canvas preserves full-display aspect, so `x=px*1000/outW`, `y=py*1000/outH` matches full-display taps. If source aspect differs materially from bounds, aspect-fit inside the dest rect.

## Failure semantics and rate limiting

- Required: at least one non-own `TYPE_APPLICATION` window (any visible split-screen app, not only `isActive`). If a visible `TYPE_INPUT_METHOD` window exists and fails, return null (app frame would hide keyboard coverage) → fallback. `TYPE_SYSTEM` bar failures are non-fatal (gaps stay black), except a failed active/focused system window (shade/keyguard) → fallback.
- `SECURE_WINDOW`: skip non-required; never bypass. If all required app windows are secure, return null → fallback without capability warning or retry spin.
- `INVALID_WINDOW`: skip that window; only fail frame if a required window is lost and nothing satisfies it.
- `NO_ACCESSIBILITY_ACCESS`/missing capability: permanent-unavailable path until service reconnect; fallback.
- `INTERNAL_ERROR`, `INVALID_DISPLAY`, timeout, exception: fallback and set AgentSession 5 s cooldown; reset on window-capture success/reconnect.
- AOSP enforces 333 ms **per window id** (`mRequestTakeScreenshotOfWindowTimestampMs`, rejects `elapsed <= 333`, records timestamp even if permission/window checks later fail). Dispatch all candidate ids concurrently in one batch (distinct ids do not block each other). Keep a per-id last-request map; enforce ≥350 ms per id (including tool-triggered early frames); batch timeout ~800 ms; close any late-arriving `HardwareBuffer`.

## Buffer handling, compositing, memory

Use one background executor and a single-flight mutex. For each result, `Bitmap.wrapHardwareBuffer(hb, colorSpace)` (null/IllegalArgumentException safe), draw into a destination-sized transparent `ARGB_8888` bitmap, then recycle the hardware bitmap and `hb.close()` in `finally` (also if wrap fails or callback is late). After callbacks/timeout, fill a scaled `ARGB_8888` canvas black, draw bitmaps in ascending layer order at their dest rects (`Paint.FILTER_BITMAP_FLAG`, SRC_OVER for transparency), recycle, JPEG-compress at `quality.coerceIn(40,85)` (default 70), recycle canvas, return `CapturedFrame(bytes, outW, outH)`. Cap candidates (~6); release everything each frame. At 1280 long side canvas ≈ 3 MB; callback-side downscaling bounds peak memory; keep conversion/encode off the main thread (<150 ms/frame target). Never log pixels.

## Fallback and prompt

Keep MediaProjection running. Frame loop: if unavailable or within 5 s failure cooldown, capture via `overlay.withInkHiddenIfNeeded { captureManager.captureFrame(maxLongSide, jpegQuality) }`; never call `withOverlaysHidden` there. `withInkHiddenIfNeeded` hides only ink, only when `hasVisibleContent()`, for a 40 ms settle, then restores ink in `NonCancellable + Main.immediate`; when ink is empty there is no hide or delay. HUD visibility is never touched in the loop. MediaProjection frames include the HUD, so the prompt must state exactly: “The floating DroidDive HUD pill (status/captions, mute/interrupt) is your own interface. On older Android versions, or when flicker-free window capture is unavailable, it may appear in screenshots; ignore it and never tap, type into, or annotate it.” (`SystemPrompt` currently has a near-identical line.)

## Corrections to BUGFIX_SQUAD.md

1. `getWindows()` is top-first; sort ascending before drawing; never rely on list order.
2. “At least one active app window” = any non-own visible app window (both split-screen panes); IME required-if-present; status/nav bar failures non-fatal.
3. `TYPE_SYSTEM` includes `TYPE_APPLICATION_OVERLAY` (own HUD and third-party overlays); own package/title filtering is mandatory.
4. Classify failures: secure-window ≠ missing capability; `NO_ACCESSIBILITY_ACCESS` = stale capability/service; one `INVALID_WINDOW` must not discard a successful split pane.
5. AOSP consumes the 333 ms timestamp even on failed calls; throttle per id before dispatch.
6. After app update AOSP normally rebinds, but OEMs may need a user toggle; never claim in-app refresh.

## Risks and validation

Risks: buffer/bounds mismatch from surface insets; rotation mid-batch (discard/fallback); `getWindows` omits fully occluded windows; third-party overlays appear as system windows; secure SystemUI/IME; low-RAM OOM (catch Throwable, cleanup, cap windows); strict-safety blocked-app check must remain before capture.

Unit tests: `scaledSize` (portrait/landscape/rotation, clamps, min 1); `windowDestRect` (full screen, split-screen both orientations, IME, bars, negative/overflow clip, empty, rounding); window-bounds→dest→normalized round-trip within 1 unit of full-display formula; ascending-layer sort from descending input with ties; window classification/filter (own HUD/ink, overlays, divider/control, app/IME/system); per-id 350 ms throttle and failure mapping; JPEG quality clamp.

Emulator/manual (API 34/35): zero HUD blink at 1 FPS (visual + visibility/log check); frames exclude HUD/ink and include app+IME+status/nav; portrait/landscape, split-screen, keyboard, dialogs, PiP; rapid post-tool frame yields no `INTERVAL_TIME_SHORT`; secure test app → fallback; API 33 or capability missing → HUD never hidden, ink hidden only when present and restored on success/cancel; update/re-enable flow; 5-minute memory soak.
