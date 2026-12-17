# DroidDive — Worker Workstreams & File Ownership

Repo root: `/root/droiddive-android`. Package: `dev.droiddive.android`.
Every worker: only write files you own. Never run `git`, `gh`, or push. Never print real keys.
Do not run concurrent Gradle builds unless your assignment explicitly says so (the lead runs the
build/test loop; Gradle + 6 GB RAM cannot take 20 daemons). Write clean, compiling Kotlin.

## Shared, lead-owned contracts (read these before coding)
- `app/src/main/java/dev/droiddive/android/control/ScreenController.kt`
  - `data class ToolResult(ok, message, data: JsonObject)`
  - `interface AnnotationSink { fun addInk(shape: InkShape); fun clearInk() }`
  - `interface ScreenController` with: `screenGeometry()`, `tap`, `longPress`, `swipe`, `scroll`,
    `typeText(text, submit, clearExisting)`, `pressKey`, `openApp`, `openUrl`, `waitMillis`,
    `getUiTree(maxElements, interactiveOnly)`, `tapText(text, exact, index)`, `drawAnnotation(...)`,
    `clearAnnotations()`. All suspend except geometry. Coordinates are normalized 0..1000.
- `app/src/main/java/dev/droiddive/android/runtime/AgentRuntime.kt`
  - `AgentPhase { IDLE, CONNECTING, LIVE, THINKING, SPEAKING, ERROR }`
  - `TranscriptRole { USER, AGENT, SYSTEM, TOOL }`, `TranscriptEntry`, `AgentUiState`
  - `object AgentRuntime` with `state: StateFlow<AgentUiState>`, `setPhase`, `beginSession`,
    `endSession(error?)`, `setMicMuted`, `setActiveTool`, `setError`, `incrementFrameCount`,
    `appendTranscript(role, fragment)`, `sealTranscript()`, `dismissError()`.
- `data/AppSettings.kt` (W03): `enum ThinkingLevel { MINIMAL, LOW, MEDIUM, HIGH }`;
  `data class AppSettings(model="gemini-4-live", voiceName="Zephyr", thinkingLevel=MINIMAL,
  screenFps=1.0f, jpegQuality=60, maxFrameLongSide=1024, proactiveVideo=false,
  strictSafety=true, customInstructions="", hapticFeedback=true)`.
- `data/SettingsStore.kt` (W03): `class SettingsStore(context: Context)` with
  `fun load(): AppSettings`, `fun save(settings: AppSettings)`, `fun getApiKey(): String?`,
  `fun saveApiKey(apiKey: String)`, `fun clearApiKey()`, `fun hasApiKey(): Boolean`.
  Also pure `object SettingsValidation { fun normalize(settings: AppSettings): AppSettings;
  fun isValidApiKeyFormat(key: String): Boolean; const val VOICES: List<String> }` (unit-testable).
- `protocol/LiveMessages.kt` + `LiveProtocol.kt` + `LiveClient.kt` (W04) — see worker 04 below.
- `overlay/InkShape.kt` (W09):
  `sealed interface InkShape { data class Box(x,y,w,h,label?); data class Circle(x,y,radius,label?);
  data class Arrow(x1,y1,x2,y2,label?); data class TextLabel(x,y,text); data class Ripple(x,y,longPress=false) }`
  where x/y/radius/w/h are normalized 0..1000 floats.
- `control/AgentAccessibilityService.kt` (W07): companion `fun isEnabled(context: Context): Boolean`,
  `fun isConnected(): Boolean`, `fun instance(): AgentAccessibilityService?`.
- `audio/AudioInput.kt` (W05): `class AudioInput(onChunk: (ByteArray) -> Unit, onError: (String) -> Unit = {})`
  with `fun start(): Boolean`, `fun stop()`, `fun setMuted(muted: Boolean)`, `val isRunning: Boolean`.
  Emits raw 16 kHz mono PCM16 little-endian chunks (~100 ms = 3200 bytes).
- `audio/AudioOutput.kt` (W05): `class AudioOutput` with `fun start(): Boolean`,
  `fun playPcm16(pcm: ByteArray)`, `fun interrupt()`, `fun stop()`, `val isPlaying: Boolean`.
  Accepts 24 kHz mono PCM16 little-endian. Never blocks the WebSocket reader.
- `capture/ScreenCaptureManager.kt` (W06): `data class CapturedFrame(val jpeg: ByteArray, val width: Int, val height: Int)`;
  `class ScreenCaptureManager(context: Context)` with `fun start(resultCode: Int, data: Intent, maxLongSide: Int, jpegQuality: Int): Boolean`,
  `suspend fun captureFrame(): CapturedFrame?`, `val isRunning: Boolean`, `fun stop()`.
- `overlay/OverlayController.kt` (W09): `interface Callbacks { fun onToggleMute(); fun onStop(); fun onOpenApp() }`;
  `class OverlayController(context: Context, callbacks: Callbacks)` with `fun showHud()`, `fun hideHud()`,
  `fun showInk()`, `fun hideInk()`, `fun removeAll()`, `fun render(state: AgentUiState)`,
  `fun addInk(shape: InkShape)`, `fun clearInk()`, `fun addRipple(xNorm: Float, yNorm: Float, longPress: Boolean = false)`,
  `suspend fun <T> withOverlaysHidden(block: suspend () -> T): T`, `fun destroy()`, `val isHudVisible: Boolean`.
- `agent/AgentTools.kt` (W12): `object AgentToolCatalog { fun declarations(thinkingLevel: ThinkingLevel): JsonArray; fun names(): Set<String> }`
  and `object SystemPrompt { fun build(settings: AppSettings): String }`.
- `agent/AgentToolExecutor.kt` (W12): `class AgentToolExecutor(private val screen: ScreenController)`
  with `suspend fun execute(call: ToolCallItem): JsonObject` returning a ready FunctionResponse JSON
  object `{ "id": ..., "name": ..., "response": { "ok": ..., "message": ..., ...data } }`; never throws;
  unknown tools return ok=false.
- `control/SafetyPolicy.kt` (W13): pure Kotlin. `class SafetyPolicy(strict: Boolean = true)` with
  `fun checkAction(packageName: String?, action: String): Decision`, `fun checkTextInput(packageName: String?,
  text: String, isPasswordField: Boolean): Decision`, `fun checkToolCallCount(countInTurn: Int): Decision`,
  `sealed interface Decision { data object Allow; data class Deny(val reason: String) }`, and
  `fun isBlockedPackage(packageName: String?): Boolean`. Include banking/payment + system settings +
  permission controller + package installer patterns. W08/W12 call it.
- `service/AgentSession.kt` (W14): orchestrator; see worker 14.
- `service/AgentForegroundService.kt` + `NotificationHelper.kt` (W20): see worker 20.
- `MainActivity.kt` + `ui/DroidDiveApp.kt` + `ui/HomeScreen.kt` + `ui/HomeComponents.kt` (W10).
- `ui/SettingsScreen.kt` + `ui/Onboarding.kt` (W11): compose settings with exact signature
  `@Composable fun SettingsScreen(settings: AppSettings, hasApiKey: Boolean, onSave: (AppSettings, String?) -> Unit, onClearApiKey: () -> Unit, onBack: () -> Unit)`.
- `ui/theme/Theme.kt` (W18): `@Composable fun DroidDiveTheme(darkTheme: Boolean = true, content: @Composable () -> Unit)`.
- Tests live in `app/src/test/java/dev/droiddive/android/...` mirroring the package. JUnit4.

## Workers
- **W01 Build & CI** — `.github/workflows/ci.yml`, `tools/verify.sh`, `tools/build_apk.sh`, `docs/BUILD.md`. Do not edit app build files unless the lead asks.
- **W02 Manifest & Resources** — `app/src/main/AndroidManifest.xml`, `res/values/strings.xml`, `res/values/themes.xml`, `res/values/colors.xml`, `res/xml/network_security_config.xml`, `res/xml/backup_rules.xml`, `res/xml/data_extraction_rules.xml`.
- **W03 Settings & Key Storage** — `data/AppSettings.kt`, `data/KeystoreCipher.kt`, `data/SettingsStore.kt`, `test/.../data/SettingsLogicTest.kt`.
- **W04 Live Protocol** — `protocol/LiveMessages.kt`, `protocol/LiveProtocol.kt`, `protocol/LiveClient.kt`, `test/.../protocol/LiveProtocolTest.kt`.
- **W05 Audio** — `audio/AudioInput.kt`, `audio/AudioOutput.kt`.
- **W06 Screen Capture** — `capture/ScreenCaptureManager.kt`.
- **W07 Accessibility** — `control/AgentAccessibilityService.kt`, `control/UiTree.kt`, `res/xml/accessibility_service_config.xml`.
- **W08 System Control** — `control/AndroidScreenController.kt`, `control/AppLauncher.kt`.
- **W09 Overlay & Ink** — `overlay/InkShape.kt`, `overlay/InkOverlayView.kt`, `overlay/HudOverlayView.kt`, `overlay/OverlayController.kt`, `test/.../overlay/InkShapeTest.kt`.
- **W10 Home UI** — `MainActivity.kt`, `ui/DroidDiveApp.kt`, `ui/HomeScreen.kt`, `ui/HomeComponents.kt`.
- **W11 Settings & Onboarding UI** — `ui/SettingsScreen.kt`, `ui/Onboarding.kt`.
- **W12 Agent Tools & Prompt** — `agent/AgentTools.kt`, `agent/SystemPrompt.kt`, `agent/AgentToolExecutor.kt`, tests.
- **W13 Safety** — `control/SafetyPolicy.kt`, `test/.../control/SafetyPolicyTest.kt`, `docs/security/SAFETY_RULES.md`.
- **W14 Session Orchestrator** — `service/AgentSession.kt`.
- **W15 Protocol Fixtures & Mock Server** — `tools/mock_live_server.py`, `tools/fixtures/*.json`, `docs/technical/MOCK_SERVER.md`, `test/.../protocol/ProtocolFixtureTest.kt`.
- **W16 QA Unit Tests** — `test/.../runtime/AgentRuntimeTest.kt`, `test/.../control/UiTreeTest.kt`, `test/.../overlay/InkGeometryTest.kt` (only if helper exists; otherwise test InkShape/Overlay geometry via pure functions requested from W09; coordinate via lead). Prefer adding tests for existing pure code; do not duplicate W03/W04/W12/W13 tests.
- **W17 User Docs** — `README.md`, `docs/USER_GUIDE.md`, `docs/FAQ.md`, `docs/PRIVACY.md`, `docs/architecture/OVERVIEW.md` (draft from CHARTER/contracts; lead updates facts at integration).
- **W18 Brand & Theme** — `ui/theme/Theme.kt`, `res/drawable/ic_launcher_foreground.xml`, `res/drawable/ic_launcher_background.xml`, `res/drawable/ic_stat_droiddive.xml`, `res/mipmap-anydpi-v26/ic_launcher.xml`, `res/mipmap-anydpi-v26/ic_launcher_round.xml`, `docs/brand/BRAND.md`.
- **W19 Release & Integration QA** — spawned after code compiles: build, fix compile errors (lead coordinates), `dist/`, `docs/QA_REPORT.md`, `docs/RELEASE_NOTES.md`, `tools/make_release.sh`.
- **W20 Service & Notification** — `runtime/AgentSessionHost.kt`? No: `service/AgentForegroundService.kt`, `service/NotificationHelper.kt`, `service/ServiceContract.kt` (companion helper for intents; keep start/stop/toggle/sendText static methods there and service delegates).
