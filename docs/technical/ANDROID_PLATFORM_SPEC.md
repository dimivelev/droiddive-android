# DroidDive — Platform & Media Specification

**Status:** v1, 2026-12-17 · **Owner:** PM-3 (Android Platform & Media) · **Target:** `dev.droiddive.android`, minSdk 26, compileSdk/targetSdk 37, platform `android-37.1`. All sources accessed **2026-12-17** (§9).

## 1. Manifest, foreground service, capture lifecycle

Permissions: `INTERNET`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MEDIA_PROJECTION`, `FOREGROUND_SERVICE_MICROPHONE`, `RECORD_AUDIO`, `POST_NOTIFICATIONS`, `SYSTEM_ALERT_WINDOW`. Service:

```xml
<service android:name=".service.DroidDiveSessionService" android:exported="false"
    android:foregroundServiceType="mediaProjection|microphone" />
```

Type-specific FGS permissions are normal (install-time) on API 34+. Do **not** add `specialUse` (covered; needs Play justification) or `dataSync` (6 h cap on API 35+). If `RECORD_AUDIO` is denied, start with only `FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION` (text-only); including `microphone` without it throws `SecurityException` in `startForeground()`.

**Per-session order (API 34+):**

1. User taps **Go Live** in visible `MainActivity`; launch `ActivityResultContracts.StartActivityForResult` with `MediaProjectionManager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())` on API 34+ (whole display; OEM may override) else `createScreenCaptureIntent()`.
2. On `RESULT_OK`, pass `resultCode` + `resultData` extras to `ContextCompat.startForegroundService()`. Never cache/reuse the consent `Intent`; each session needs fresh consent and no active prior session.
3. In `onStartCommand()`, create the notification channel (API 26+) and immediately call `ServiceCompat.startForeground(service, ID, notification, FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or FOREGROUND_SERVICE_TYPE_MICROPHONE)`. Consent must precede this.
4. Only after `startForeground()` succeeds, call `MediaProjectionManager.getMediaProjection(resultCode, resultData)`; otherwise API 34+ throws `SecurityException`.
5. Call `projection.registerCallback(callback, handler)` **before** `createVirtualDisplay()`; missing callback throws `IllegalStateException` on API 34+.
6. Call `createVirtualDisplay("droiddive", w, h, densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, imageReader.surface, null, handler)` **once per `MediaProjection`**; a second call throws `SecurityException`.

**Rotation / resize / stop.** Keep capture in the service (rotation never re-consents). In `MediaProjection.Callback.onCapturedContentResize(w, h)`: create a new `ImageReader`/`Surface`, call `virtualDisplay.resize(w, h, densityDpi)` and `virtualDisplay.setSurface(newSurface)`, release old surface/reader. Do not call `createVirtualDisplay()` again. `onStop()` fires on user stop, another projection starting, process death, or screen lock (API 35 QPR1+ auto-stop): release `VirtualDisplay`, `ImageReader`, `Surface`, unregister callback, end session, stop FGS, show "capture stopped — Go Live to re-consent". Call `MediaProjection.stop()` on user stop.

**Android 15+.** QPR1+ adds a status-bar chip and auto-stops capture on lock. Screenshare protection may redact notifications/passwords in frames. API 35+ forbids starting `mediaProjection`/`microphone` FGS from `BOOT_COMPLETED`, and background SAW-based FGS starts require a visible `TYPE_APPLICATION_OVERLAY` window first. API 37 background audio needs a while-in-use FGS — start from foreground Activity and keep it active.

## 2. Screen capture pipeline

Screen pixels: `WindowManager.getMaximumWindowMetrics().bounds` (API 30+), else `Display.getRealMetrics()` (26–29); density from `Configuration.densityDpi`. Use `ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)` (`maxImages >= 2` for `acquireLatestImage()`) and `setOnImageAvailableListener(listener, Handler(handlerThread.looper))`.

Per image: `plane = image.planes[0]`; `paddedWidth = plane.rowStride / plane.pixelStride`. Row padding makes `rowStride > width * pixelStride`: allocate `Bitmap.createBitmap(paddedWidth, height, ARGB_8888)`, rewind and `copyPixelsFromBuffer(plane.buffer)`, crop `Bitmap.createBitmap(padded, 0, 0, w, h)`, recycle intermediate, `image.close()` in `finally`. Scale so long side `<= 1024 px` (`scale = min(1f, 1024f / max(w, h))`, `Bitmap.createScaledBitmap`), then `compress(JPEG, 75, baos)`; drop frames > ~500 KB.

Throttle to **<= 1 FPS** via a 1000 ms monotonic tick (`SystemClock.uptimeMillis()`), one capture in flight; never encode on the main thread. **Hide our overlays:** `TYPE_APPLICATION_OVERLAY` windows are captured. Set ink/HUD roots `View.INVISIBLE`, wait for a frame rendered after hiding (discard ~2 frames or require later timestamp), acquire/encode, restore `View.VISIBLE`. Never use `FLAG_SECURE` on overlays (black-boxes the region).

## 3. AccessibilityService

Manifest: service with `android:permission="android.permission.BIND_ACCESSIBILITY_SERVICE"`, `android:exported="true"`, intent-filter `android.accessibilityservice.AccessibilityService`, and meta-data `android.accessibilityservice` → `@xml/accessibility_service_config`.

```xml
<accessibility-service xmlns:android="http://schemas.android.com/apk/res/android"
    android:description="@string/accessibility_desc"
    android:accessibilityEventTypes="typeWindowStateChanged|typeWindowContentChanged|typeViewClicked|typeViewFocused|typeViewTextChanged|typeViewScrolled"
    android:accessibilityFeedbackType="feedbackGeneric"
    android:notificationTimeout="100"
    android:accessibilityFlags="flagDefault|flagReportViewIds|flagIncludeNotImportantViews|flagRetrieveInteractiveWindows"
    android:canRetrieveWindowContent="true"
    android:canPerformGestures="true" />
```

Avoid `typeAllMask`; do not request touch exploration. **Enabled check:** parse colon-separated `Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES` for `ComponentName(ctx, DroidDiveAccessibilityService::class.java).flattenToString()` (or short form), cross-check `AccessibilityManager.getEnabledAccessibilityServiceList(FEEDBACK_ALL_MASK)`, and bound-instance state from `onServiceConnected()`/`onUnbind()`.

**Gestures:** `dispatchGesture(GestureDescription.Builder().addStroke(StrokeDescription(path, 0, duration)).build(), GestureResultCallback, null)`. Limits: `getMaxStrokeCount()`, `getMaxGestureDuration()`. `Path` needs one non-empty contour with non-negative bounds; zero-length `moveTo` is a stationary touch with positive duration. Tap: `moveTo(x,y)`, 50 ms. Long-press: 600–800 ms. Swipe: `moveTo`/`lineTo`, 200–400 ms. Use screen pixels, clamp to bounds, reject out-of-screen; a new gesture cancels any in-progress one; handle `onCompleted`/`onCancelled`.

**Actions:** `performAction(AccessibilityNodeInfo.ACTION_CLICK)` (if not clickable, walk parents or tap `getBoundsInScreen()` center); `ACTION_SCROLL_FORWARD`/`ACTION_SCROLL_BACKWARD`; text via `ACTION_SET_TEXT` with `Bundle` key `ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE` after `ACTION_FOCUS` (require `isEditable`). Fallback: `ClipboardManager.setPrimaryClip(ClipData.newPlainText(...))`, focus node, `performAction(ACTION_PASTE)`; if unsupported, long-press and click a "Paste" node from `findAccessibilityNodeInfosByText`; clear clipboard. Never read clipboard (restricted API 29+). `performGlobalAction`: `GLOBAL_ACTION_BACK`, `GLOBAL_ACTION_HOME`, `GLOBAL_ACTION_RECENTS`, `GLOBAL_ACTION_NOTIFICATIONS`, `GLOBAL_ACTION_QUICK_SETTINGS`, `GLOBAL_ACTION_POWER_DIALOG`, `GLOBAL_ACTION_LOCK_SCREEN`.

**Tree:** from `rootInActiveWindow` (or `windows` with `FLAG_RETRIEVE_INTERACTIVE_WINDOWS`) emit `className`, `text` (mask if `isPassword`), `contentDescription`, `viewIdResourceName`, `clickable`/`longClickable`/`scrollable`/`editable`/`checked`/`enabled`, and bounds normalized 0–1000: `round(left * 1000 / screenW)`, etc. Cap at ~400 nodes, depth 30; skip invisible; recycle nodes; never cache `AccessibilityNodeInfo`.

**Safety:** derive package from top `TYPE_APPLICATION` window/root. Before returning a tree **and** before every action, refuse if package is blocklisted (banking/payment, `com.android.settings`, `com.android.systemui`, permission/installer packages, our package), coordinates are outside 0–1000, or node is stale/password. Bound text and tool-call size.

## 4. Audio

**Capture:** `AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION).setAudioFormat(AudioFormat.Builder().setEncoding(ENCODING_PCM_16BIT).setSampleRate(16000).setChannelMask(CHANNEL_IN_MONO).build()).setBufferSizeInBytes(max(AudioRecord.getMinBufferSize(16000, CHANNEL_IN_MONO, ENCODING_PCM_16BIT) * 2, 6400)).build()`. Require `state == STATE_INITIALIZED`; start only while `RECORD_AUDIO` is granted and FGS `microphone` type is active. Dedicated thread with `Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)`; read 20 ms frames (320 samples = 640 bytes) with `read(buf, 0, len, READ_BLOCKING)`; on `read() < 0` restart/stop; stream base64 PCM16. On stop/mute: `stop()`, `release()`.

**Playback:** `AudioAttributes` = `USAGE_ASSISTANT` + `CONTENT_TYPE_SPEECH`. `AudioTrack.Builder().setAudioAttributes(attrs).setAudioFormat(AudioFormat.Builder().setEncoding(ENCODING_PCM_16BIT).setSampleRate(24000).setChannelMask(CHANNEL_OUT_MONO).build()).setTransferMode(MODE_STREAM).setBufferSizeInBytes(max(getMinBufferSize(24000, CHANNEL_OUT_MONO, ENCODING_PCM_16BIT), 7680)).setPerformanceMode(PERFORMANCE_MODE_LOW_LATENCY).build()`. Dedicated `Process.THREAD_PRIORITY_AUDIO` thread; `write(bytes, 0, n, WRITE_BLOCKING)`. On `serverContent.interrupted`: discard queued PCM, `pause()`, `flush()`, `play()` on next audio. On stop: `pause()`, `flush()`, `stop()`, `release()`.

**Focus:** `AudioManager.requestAudioFocus(AudioFocusRequest.Builder(AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(attrs).setWillPauseWhenDucked(true).setOnAudioFocusChangeListener(listener).build())`; require `AUDIOFOCUS_REQUEST_GRANTED`; abandon on stop. `AUDIOFOCUS_LOSS` → pause/flush, no auto-resume; `LOSS_TRANSIENT`/`CAN_DUCK` → pause; `GAIN` → resume if active. API 35+: focus needs top app/FGS; API 37: background audio needs WIU FGS (ours is).

## 5. Overlays (SYSTEM_ALERT_WINDOW)

Require `Settings.canDrawOverlays(ctx)` before `addView`. Use `TYPE_APPLICATION_OVERLAY`, `PixelFormat.TRANSLUCENT`, and a window context (`createWindowContext(TYPE_APPLICATION_OVERLAY, null)` on API 30+).

- **Ink (click-through):** `MATCH_PARENT`; flags `FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCHABLE | FLAG_LAYOUT_IN_SCREEN`; `layoutInDisplayCutoutMode = LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS` (guard API 28+); set **`lp.alpha = min(0.8f, InputManager.getMaximumObscuringOpacityForTouch())`** (e.g. 0.79f). API 31+: a non-touchable SAW window with alpha > 0.8 blocks touch pass-through unless it is the only SAW window from our UID on the touch path. Draw annotations on a custom View `Canvas`/`Paint`.
- **HUD (interactive):** `WRAP_CONTENT`; flags `FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCH_MODAL | FLAG_LAYOUT_IN_SCREEN` (no `FLAG_NOT_TOUCHABLE`); always-visible Stop plus mute/captions. Set `lp.x/lp.y` (gravity `TOP|START`), clamped using `WindowMetrics` and `WindowInsets.Type.systemBars() or displayCutout()` (API 30+; `DisplayCutout` safe insets 28+). Touch: record `rawX/rawY` + initial `lp.x/y` on `ACTION_DOWN`, update with `WindowManager.updateViewLayout` on `ACTION_MOVE`, treat movement below `ViewConfiguration.scaledTouchSlop` as tap. Avoid `ComposeView` in overlays: it needs `ViewTreeLifecycleOwner`, `ViewTreeSavedStateRegistryOwner`, `ViewTreeViewModelStoreOwner` set manually (else crash/leak); use Views.

Other apps can hide ours via `HIDE_OVERLAY_WINDOWS` (API 31+); handle `onWindowVisibilityChanged`. API 30+ projection may auto-grant undeclared `SYSTEM_ALERT_WINDOW` only until capture stops; recheck `canDrawOverlays` after.

## 6. MainActivity permission flow

Register launchers as Activity fields (before `STARTED`) or via `rememberLauncherForActivityResult`:

- `ActivityResultContracts.RequestPermission()` → `RECORD_AUDIO` (check `ContextCompat.checkSelfPermission`).
- API 33+: `RequestPermission()` → `POST_NOTIFICATIONS`. FGS still starts if denied (Task Manager only); do not block Go Live.
- Overlay: `StartActivityForResult()` with `Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))`; catch `ActivityNotFoundException`, fall back to `ACTION_MANAGE_OVERLAY_PERMISSION` or `ACTION_APPLICATION_DETAILS_SETTINGS`; recheck `Settings.canDrawOverlays` in `onResume`.
- Accessibility: `StartActivityForResult()` with `Settings.ACTION_ACCESSIBILITY_SETTINGS`; recheck in `onResume`.
- Projection: `StartActivityForResult()` per §1; on `RESULT_OK` immediately start FGS with result extras.

**minSdk 26:** use `ServiceCompat.startForeground` (handles API < 29 type bits); `Build.VERSION.SDK_INT` guards for 33, 34 (`MediaProjectionConfig`), 31 (opacity/`HIDE_OVERLAY_WINDOWS`), 30 (`WindowMetrics`; fallback `Display.getRealMetrics` on 26–29), 28 (`FOREGROUND_SERVICE`, cutout); create channel unconditionally; set `PendingIntent.FLAG_IMMUTABLE` and explicit `android:exported` always.

## 7. OEM gotchas

- **Xiaomi/Redmi/POCO (MIUI/HyperOS):** Autostart, battery "No restrictions", and separate "Display pop-up windows while running in background" permission (overlays fail even with SAW); OEM intents vary — best-effort deep links in try/catch.
- **Huawei/EMUI/HarmonyOS:** "App launch" → Auto-launch + background running; battery optimization off.
- **Samsung One UI:** Battery → Unrestricted; remove from "Sleeping/Deep sleeping apps"; disable "Put unused apps to sleep".
- **OnePlus/Oppo/Realme/Vivo:** autostart + background battery allowance; lock in recents.
- **Common:** guide to `ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS` (avoid `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` and Play-sensitive `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`). Android 13+ sideloads may hit "Restricted settings" blocking accessibility/notification access (allow via App info menu). Never claim programmatic OEM grants; provide a help screen and re-verify on resume.

## 8. Compatibility matrix

|API|Change|Handling|
|---|---|---|
|26–27|`TYPE_APPLICATION_OVERLAY`; channels; `USAGE_ASSISTANT`|Overlay type; channel before FGS|
|28|`FOREGROUND_SERVICE`; cutout APIs|Declare permission; guard cutout mode|
|29|FGS `mediaProjection` type; clipboard read restricted|Manifest type; write + `ACTION_PASTE`|
|30|`WindowMetrics`; `createWindowContext`; projection auto-grants SAW until stop|Window context; recheck overlay|
|31|Overlay pass-through opacity ≤ 0.8; `HIDE_OVERLAY_WINDOWS`; FGS background-start ban; PendingIntent mutability; exported|Ink `lp.alpha` ≤ 0.8; foreground FGS start; `FLAG_IMMUTABLE`|
|32|MediaProjection aspect-ratio scaling|Recompute capture dimensions|
|33|`POST_NOTIFICATIONS` runtime; clipboard preview|Request permission; no clipboard reads|
|34|FGS types/permissions; per-session consent; callback before `createVirtualDisplay`; FGS before `getMediaProjection`; app screen sharing; `onCapturedContentResize`|§1 ordering; `MediaProjectionConfig`; `resize`/`setSurface`|
|35|Edge-to-edge; audio focus needs top app/FGS; QPR1 chip + lock auto-stop; SAW FGS needs visible overlay; no `BOOT_COMPLETED` media/mic FGS; redaction|Compose insets; handle `onStop()`; foreground start; expect redaction|
|36|Edge-to-edge opt-out gone; predictive back default; large-screen orientation ignored; 16 KB pages|`OnBackPressedDispatcher`; adaptive layouts|
|37|Background audio requires WIU FGS; `ACCESS_LOCAL_NETWORK`; static-final reflection blocked; ECH default|Foreground-started FGS; no LAN calls; no reflection hacks|

**Top pitfalls:** reused consent `Intent`/second `createVirtualDisplay()` or `startForeground()` after `getMediaProjection()` → `SecurityException`; missing callback → `IllegalStateException`; ignored `rowStride` → skewed JPEG; ink `alpha=1f` → blocked touches on API 31+; `ComposeView` in overlay → lifecycle crash; stale-node actions → safety bypass; background mic FGS start → `ForegroundServiceStartNotAllowedException`.

## 9. Sources (accessed 2026-12-17)

- https://developer.android.com/media/grow/media-projection
- https://developer.android.com/reference/android/media/projection/MediaProjectionManager
- https://developer.android.com/develop/background-work/services/fgs/service-types
- https://developer.android.com/about/versions/14/behavior-changes-14 · https://developer.android.com/about/versions/14/changes/fgs-types-required
- https://developer.android.com/about/versions/15/behavior-changes-15 · https://developer.android.com/about/versions/15/behavior-changes-all
- https://developer.android.com/about/versions/16/behavior-changes-16 · https://developer.android.com/about/versions/17/behavior-changes-17 · https://developer.android.com/about/versions/17/changes/bg-audio
- https://developer.android.com/guide/topics/ui/accessibility/service · https://developer.android.com/reference/android/accessibilityservice/AccessibilityService · https://developer.android.com/reference/android/accessibilityservice/GestureDescription.StrokeDescription
- https://developer.android.com/media/optimize/audio-focus
- https://developer.android.com/reference/android/view/WindowManager.LayoutParams · https://developer.android.com/about/versions/12/behavior-changes-12
- https://developer.android.com/training/permissions/requesting · https://developer.android.com/develop/ui/views/notifications/notification-permission · https://developer.android.com/reference/androidx/activity/result/contract/ActivityResultContracts
- https://developer.android.com/reference/android/media/ImageReader
