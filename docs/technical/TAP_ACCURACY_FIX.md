# Skydive Android — Tap Accuracy Fix (v0.1.0-alpha.2)

Status: implementation-ready · Owner: BF-ARCH-3 (W24/W25/W26/W21 coordination)

## 1. Root causes (ranked by likely impact)

| # | Cause | Effect | Fix |
|---|---|---|---|
| 1 | **Raw visual coords; no snap** | Model estimates 0..1000 from pixels; routine 10–80px misses are uncorrected. | Snap `tap`/`long_press` to nearby accessible targets. |
| 2 | **Three geometry sources** | `UiTree` uses `Resources.getSystem`, service clamps with `resources.displayMetrics`, controller uses `currentWindowMetrics`; insets/rotation/split-screen shift everything. | One `FullDisplay` resolver everywhere. |
| 3 | **Stale frames** | Loop sleeps a full interval after tools; model acts on pre-action image. | On-demand frame within ≤1 FPS budget. |
| 4 | **1024px / JPEG 60** | Small labels/icons blur; estimation error grows. | 1280px / JPEG 70 defaults. |
| 5 | **Rotation / stale virtual display** | MediaProjection display keeps start dimensions; rotated frame mismatches action geometry. | Window capture (API 34+), geometry checks/resize on fallback. |
| 6 | **Tool-choice prompt** | Doesn't rank `tap_text` > node centers > raw; no ignore-HUD/verify rule. | Update prompt + tool descriptions, names/args unchanged. |
| 7 | **HUD/ink in frames** | HUD pill covers content and is clickable; hiding it changes pixels/blinks. | Window capture excludes overlays; prompt ignores HUD; snapping excludes own package. |

## 2. Smart tap snapping

Bounded BFS over `windows` (≤1500 nodes, depth ≤30) in `AgentAccessibilityService`: include `TYPE_APPLICATION` and `TYPE_INPUT_METHOD` windows; skip own package (HUD/ink), `TYPE_ACCESSIBILITY_OVERLAY`, split divider, and `SafetyPolicy.isBlockedPackage` packages. Node predicate: visible, enabled, `visibleRect = bounds ∩ display` non-empty, `4dp² ≤ area ≤ 0.35 × displayArea` (rejects full-screen/list containers), and `clickable || checkable || editable || longClickable`. Tap candidates exclude long-clickable-only nodes; long-press candidates prefer them.

Tolerance: `28dp × density` px. Distance = 0 inside `visibleRect`, else Euclidean edge distance. Containing always beats near:
- **Containing:** smallest area; ties → preference (tap: clickable > checkable > editable; long-press: longClickable > clickable > checkable > editable) → center distance → BFS order.
- **Near (≤28dp):** smallest edge distance; ties → area → preference → center distance → order.
- No candidate → raw gesture at clamped request.

Execution:
- **Tap:** clickable target → `ACTION_CLICK` (`accessibility_click`); if false, center gesture (`gesture_center`). Checkable/editable but not clickable → center gesture. Failed center gesture fails the tool; never taps elsewhere.
- **Long press:** gesture at target center for requested duration (300..2000ms), `gesture_center`; ACTION_LONG_CLICK ignores duration, so use only if gesture fails and node is long-clickable (`long_click_action`).
- **Raw:** gesture at clamped requested point, `gesture_raw`, `snapped=false`.
- **Actual point:** target visible-rect center rounded/clamped to `[0,w-1]×[0,h-1]`, or clamped raw point; convert back via `toNorm`. Ripple always uses actual normalized coords (including ACTION_CLICK). Never fail silently after snap.
- **Payload:** keep requested `x,y`; add `snapped`, `actual_x`,`actual_y` (normalized), `target` (`{label, class}`; capped text/desc, `"[password]"` for password nodes, simple class), `method`; long-press keeps `durationMs`. Failures return `ok=false`.
- **Safety:** `checkAction` runs before traversal; never snap to own/blocked package nodes; password label redacted; target reported so the model sees unintended 28dp snaps.

## 3. Unified full-display geometry

Resolve `FullDisplay(widthPx,heightPx,densityDpi)` once per action/capture from a **non-Activity (service/application) context**: API 30+ `WindowManager.currentWindowMetrics.bounds` (includes status/nav/cutout; Activity context returns only its window in split-screen); fallback `DisplayManager` default display `getRealMetrics` (current rotation), then `resources.displayMetrics`. Never subtract insets. `getBoundsInScreen` and `GestureDescription` use the same screen-pixel origin; clamp to `w-1,h-1`.

- `UiTree.collect(..., screenWidth=0, screenHeight=0)` normalizes with passed full-display dimensions; controller computes geometry once and passes it to `collect`, pixel conversion, and `service.smartTap`. Split-screen lower-window node offsets are correct against full display.
- **Window capture compositing:** full canvas size via `scaledSize(fullW,fullH,maxLongSide)`; each window drawn at `windowDestRect(bounds,outW,outH,fullW,fullH)` on a black full-display-aspect canvas. JPEG 0..1000, UiTree and taps share one mapping. Discard capture if geometry changes mid-composite; rotation is current automatically. MediaProjection fallback must recreate/resize VirtualDisplay+ImageReader or drop frames when orientation changes; add optional `fullWidthPx/fullHeightPx/rotation/timestampMs` to `CapturedFrame` so stale frames are rejected.

## 4. Frame quality and freshness

Defaults 1280px / JPEG 70 in `AppSettings`, `AccessibilityWindowCapturer`, and `ScreenCaptureManager.start` defaults/constants (ranges unchanged). Window capture removes HUD/ink; fallback keeps HUD visible. `AgentSession` tracks `lastFrameSentElapsedMs` and coalesced `frameRequested`, set on tool responses and `sendText`; wait `max(0, interval − sinceLastSent)` when requested, else remaining interval, ≤1 FPS; update timestamp only on successful send. Optional ~100ms settle after mutating tools inside that budget.

## 5. Prompt and tool descriptions

Keep 13 tool names and all args/ranges/defaults unchanged. `SystemPrompt` (≤420 words; existing test): coordinates are full-display 0..1000 including system bars; prefer `tap_text` for labels, else `get_ui_tree` and tap node `center`, raw coords last; `tap`/`long_press` snap within ~28dp and report actual coords/target/method—check the target; ignore floating Skydive HUD/ink and never tap it; verify with fresh frame/UI tree before next action/claim. Descriptions: `tap` (prefer tap_text/get_ui_tree centers; snap + payload; HUD warning), `long_press` (snap, duration), `get_ui_tree` (tap returned centers), `tap_text` (first choice; action then center gesture). Preserve asserted substrings (`finger up`, `defaults 200,120`, `defaults x+150,y+150`). Update `AGENT_PROMPT_AND_TOOLS.md` result table.

## 6. Pure helper APIs and tests

```kotlin
// control/TapSnapper.kt (pure Kotlin)
data class IntRect(val left:Int,val top:Int,val right:Int,val bottom:Int)
data class SnapNode(val bounds:IntRect,val clickable:Boolean,val checkable:Boolean,
 val editable:Boolean,val longClickable:Boolean,val enabled:Boolean,val visible:Boolean,
 val label:String?,val className:String?,val packageName:String,val password:Boolean,val order:Int)
enum class SnapMethod { ACCESSIBILITY_CLICK, GESTURE_CENTER, LONG_CLICK_ACTION, GESTURE_RAW }
data class SnapResult(val snapped:Boolean,val actualPxX:Int,val actualPxY:Int,
 val actualNormX:Int,val actualNormY:Int,val target:SnapNode?,val method:SnapMethod)
object TapSnapper {
 const val NEAR_TOLERANCE_DP = 28f; const val MAX_AREA_FRACTION = 0.35f
 fun snap(xPx:Int,yPx:Int,widthPx:Int,heightPx:Int,density:Float,
          nodes:List<SnapNode>,longPress:Boolean): SnapResult
}
// capture/CaptureGeometry.kt (pure core + Android resolver)
data class FullDisplay(val widthPx:Int,val heightPx:Int,val densityDpi:Int){ val density:Float }
object CaptureGeometry {
 fun toPx(norm:Int,extentPx:Int):Int; fun toNorm(px:Int,extentPx:Int):Int
 fun scaledSize(fullW:Int,fullH:Int,maxLongSide:Int):Pair<Int,Int>
 fun windowDestRect(l:Int,t:Int,r:Int,b:Int,outW:Int,outH:Int,fullW:Int,fullH:Int):IntArray
 fun normalizedRectToPx(l:Int,t:Int,r:Int,b:Int,fullW:Int,fullH:Int):IntArray
}
```

Test matrix: containing center/off-center; near-edge 20dp snaps, 45dp raw; overlapping nested row+button picks smaller; equal bounds preference tie-break; disabled/zero/invisible ignored; huge container excluded; empty nodes raw; edge clamp `w-1`; rotation portrait↔landscape; split-screen/cutout offsets; long-press center+duration and long-click fallback; long-clickable-only rejected for tap; password redaction; own/blocked package excluded; UiTree dimensions; round-trip ±1; `CaptureGeometry` scaled sizes, window rects, normalized mapping.

## 7. Flaws in `BUGFIX_SQUAD.md`

1. **Geometry contract gap:** omits `fullDisplay`/mapping helpers and rotation metadata on `CapturedFrame`; W24 must unify geometry while W21 owns `CaptureGeometry.kt`. Assign APIs; require non-Activity context for `currentWindowMetrics` (Activity bounds shrink in split-screen).
2. **Ownership gap:** `ScreenCaptureManager` still defaults 1024/60 and no owner handles rotation resize/frame rejection.
3. **Long-press ambiguity:** “ACTION_CLICK (or long-click/gesture as appropriate)” hides that `ACTION_LONG_CLICK` ignores duration; specify center gesture + center-gesture fallback on failed click.
4. **Candidate safety gaps:** no tap vs long-press distinction, own-package/HUD, blocked-package or huge-container exclusions, or exact normalized result schema.
5. **`tap_text` parity:** bypasses reported target/actual ripple; route through center gesture/snap. Docs table also disagrees with current `tap_text` payload (`index` vs bounds/matched_text).
6. **Prompt tests:** 420-word cap and asserted description substrings constrain W25 edits.
