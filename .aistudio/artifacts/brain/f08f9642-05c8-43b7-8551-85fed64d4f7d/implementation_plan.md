# Samsung One UI 7 Tilt Stack Recent Apps — Inspection Report & Implementation Plan

A standalone **One UI 7 Recent Apps** gesture action (`SwipeAction.OneUi7RecentApps`, stable ID `one_ui_7_recents`) will be integrated into your existing modified NavGesture app. It will reproduce Samsung One UI 7's fullscreen 3D overlapping Tilt Stack with velocity-driven swipe physics, a strictly minimal AMOLED-friendly layout, a synchronized bottom icon dock (with zero icons inside or above cards), Shizuku-first task discovery with `UsageStatsManager` fallback, and task-keyed screenshot caching — without altering existing features, defaults, preference keys, or floating-window behavior.

## User Review & Critical Decisions

> [!IMPORTANT]
> **No source files have been modified yet.** Review the inspection findings and architectural decisions below, then approve to begin Stage 2.

- **Earlier drag-drop floating window question**: HyperOS's native `MiuiMultiWindowUtils.startSmallFreeformForControlCenter(Context)` only accepts a `Context`, so it cannot receive drop coordinates or an "expanded" flag. Placing an expanded floating window at the exact drop point would require a separate bounds-aware freeform call. **Recommended default**: Keep that out of this One UI 7 Recent Apps milestone (or confirm if you want it added separately afterward).
- **Finding — `BuildConfig.IS_PLAY` in current build**: `app/build.gradle.kts` currently sets `buildConfigField("boolean", "IS_PLAY", "true")` (from removing product flavors during the GitHub import migration). As a result, `BankPause.canPause()` and `NavGestureAccessibilityService.listenToBankApps()` currently evaluate `!BuildConfig.IS_PLAY` as `false`. **Decision**: Leave `BuildConfig.IS_PLAY` and Bank Pause gating untouched so nothing unrelated changes, while building a combined `eventTypes`/`packageNames` subscription helper so Bank Pause logic is never overwritten.
- **Confirmed Rendering Strategy — Native Hardware-Accelerated Overlay vs. Compose-in-Service**: **Recommended default**: Render the fullscreen Tilt Stack as a dedicated hardware-accelerated `TYPE_ACCESSIBILITY_OVERLAY` `View` tree (custom `View` / `Canvas` + `VelocityTracker` + continuous exponential decay + spring settle via `Choreographer`). This avoids fragile `LifecycleOwner`/`SavedStateRegistryOwner` boilerplate inside `AccessibilityService`, needs no `SYSTEM_ALERT_WINDOW` permission, avoids Compose recomposition jitter on 120 Hz HyperOS displays, and cleans up instantaneously on Back or outside tap.
- **AIDL Strategy**: Existing `IShellUserService.aidl` already exposes `exec(in String[] args) = 1` alongside transaction IDs `2..5`. **Recommended default**: Reuse `exec(...)` for `dumpsys activity recents`, task restoration (`am`/`cmd activity`), and safe task removal (`am task remove <id>`) first — keeping `IShellUserService.aidl` transaction IDs untouched unless a hidden-API Binder call proves necessary during testing.

---

## 1. Stage 1 Mandatory Repository Inspection Report

### 1. Existing Gesture-Action Architecture
- **Core model**: `GestureAction` (`CircleToSearch` and `Run(slot, action)`), `SlotId` (`Edge(edge, zone, kind)` and `Corner(side)`), `SwipeZone` (`WHOLE`, `TOP_HALF`, `BOTTOM_HALF`), `SwipeKind` (`SHORT`, `LONG`, `WAIT`, `PAUSE`, `FAR_UP`), and `SwipeAction` sealed interface with stable `id` strings (R8-safe).
- **Tracking**: `GestureTracker` inspects only `SwipeAction.None` (to tell whether a slot is populated), never specific action names. It emits `TrackerAction` (`Armed`, `Pending`, `Fire`, `OpenSwitcher`, `CornerReady`, etc.) straight to `EdgeTouchOverlay.TouchCaptureView`.
- **Execution**: `EdgeTouchOverlay.onFire` delays settling/corner actions by `80 ms` (`SETTLE_MS`), routes `needsListPanel` actions (`RecentsList`, `FavouritesList`) to `EdgeSwitcherController`, and forwards everything else to `NavGestureAccessibilityService.onGestureAction` → `GestureActionPerformer.perform(action)`.
- **Original Recents**: `SwipeAction.Recents` executes `performGlobalAction(GLOBAL_ACTION_RECENTS)` and remains completely separate.
- **Practice & diagnostics**: `DemoPhone.effectOf` and `DemoText.practiceResult` fall through cleanly via `else`, and `FluidBubbleOverlay` renders `ActionIcon.RECENTS` / `ActionIcon.GENERIC`.

### 2. Action Registration & Preference Persistence
- **Registration**: `SwipeAction.fixed` defines picker order; `SwipeAction.offered(unsupported, current, slot)` returns `fixed` (plus `bottomFarUpOnly` only on `BOTTOM/WHOLE/FAR_UP`).
- **Decoding**: `SwipeAction.decode(stored)` scans `fixed + bottomFarUpOnly` by `.id`, safely falling back to `SwipeAction.None` on unknown IDs.
- **Storage**: `GestureSettingsRepository` stores every slot key from `SwipeSlots.ALL` (`slot_left_whole_short`, ..., `slot_bottom_short`, `slot_bottom_pause`, `slot_bottom_far_up`) plus `left_corner_shortcut` and `right_corner_shortcut` in Preferences DataStore. Adding a new `SwipeAction` object to `SwipeAction.fixed` **automatically** makes it selectable in every slot (bottom, sides, split halves, corners) and persists it with **zero** preference-key or schema changes.
- **UI picker**: `SwipeActionPicker.kt` requires exhaustive branches in `shortcutLabel`, `fixedSection`, and `fixedIcon`. Placing `OneUi7RecentApps` right after `Recents` inside `SwipeAction.fixed` and returning `FixedSection.ACTIONS` puts it directly below **Recents** under **Phone actions**.

### 3. Existing Overlay Architecture
- **Permission model**: All overlays use `WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY` owned by `NavGestureAccessibilityService` (zero `SYSTEM_ALERT_WINDOW` permission required).
- **Geometry**: `ScreenGeometry.current(context, windowManager)` reads `windowManager.currentWindowMetrics` (full-display bounds + `WindowInsets.Type.navigationBars()`), matching `MotionEvent.rawX`/`rawY`. Rotation updates trigger `DisplayManager.DisplayListener` and `onConfigurationChanged` → `reinstallIfGeometryChanged()`.
- **Existing overlays**:
  - `EdgeTouchOverlay`: thin transparent edge strips with `systemGestureExclusionRects`, alpha `0` + `FLAG_NOT_TOUCHABLE` while a stream is held.
  - `SwitcherPanelOverlay`: compact bottom-anchored `WRAP_CONTENT` panel (`Mode.ROW`, `Mode.GRID`, `Mode.MESSAGE`) + transient `DragGhostView`. **Not reused** for One UI 7 Recent Apps.
  - `FluidBubbleOverlay` & `ConfirmPillOverlay`: non-touchable visual indicators.
- **Touch safety**: `StripPause` pauses edge strips cleanly when needed, and `onStreamEnd` restores strip interactivity.

### 4. Existing Shizuku Connection & Command Execution
- **Dependencies**: `dev.rikka.shizuku:api` & `provider` `13.1.5` already configured, with `ShizukuProvider` in `AndroidManifest.xml`, `<queries>` for `moe.shizuku.privileged.api`, and ProGuard keep rules for `ShizukuShellService` and `IShellUserService**`.
- **Lifecycle**: `ShizukuManager` (`SERVICE_VERSION = 5`) tracks `ShizukuStatus` (`NOT_RUNNING`, `NEEDS_PERMISSION`, `READY`), handles binder/permission listeners, binds `ShizukuShellService` on demand with a deadlock-safe `CountDownLatch` and 3 s timeout, and retries once on dead binder.
- **AIDL (`IShellUserService.aidl`)**:
  - `exec(in String[] args) = 1` (5 s timeout, merged stdout/stderr, returns `"exit=<code>\n<output>"`)
  - `launchFloating(...) = 2`
  - `resizeFloating(...) = 3`
  - `startNativeSmallFreeform() = 4`
  - `floatAppNative(...) = 5`
  - `destroy() = 16777114`
- **Gap**: `ShizukuManager` does not yet expose a generic background-only `execCommand(context, args)` helper; adding one lets the new repository reuse the existing service without touching floating-window methods or AIDL transaction IDs.

### 5. Existing Recent-App Discovery
- **Current path**: `AppSwitcher.recentApps()` queries `UsageStatsManager.queryEvents` (30 min window, widening to 24 h if fewer than 2 non-current apps), filters by live `runningAppProcesses` when readable, excludes `HOUSEKEEPING`, self, and `CATEGORY_HOME` launchers, deduplicates by `packageName` via `RecentApps.order()`, and caps at `MAX_APPS = 8`.
- **Limitations for One UI 7 Recent Apps**: Package-only identity (cannot represent two Chrome tasks separately), drops non-running apps when `runningAppProcesses` is populated, and caps at 8 apps. We will leave `AppSwitcher` and `RecentApps` untouched and build a separate task-oriented `RecentTaskRepository`.

### 6. Accessibility Event Configuration
- **`accessibility_service_config.xml`**: Declares `android:canPerformGestures="true"`, `android:canRetrieveWindowContent="false"`, `android:accessibilityFeedbackType="feedbackGeneric"`, and **no** `android:eventTypes`.
- **Missing capability**: `android:canTakeScreenshot="true"` is **not** yet declared. Because `minSdk = 30`, `AccessibilityService.takeScreenshot(Display.DEFAULT_DISPLAY, executor, callback)` is natively supported once declared, while keeping `canRetrieveWindowContent="false"`.
- **Dynamic events**: Only `NavGestureAccessibilityService.listenToBankApps()` mutates `serviceInfo.eventTypes` and `serviceInfo.packageNames` at runtime.

### 7. Bank Pause Dependencies
- `BankPause` relies on `TYPE_WINDOW_STATE_CHANGED` filtered to `bankApps` (`NavGestureAccessibilityService.onAccessibilityEvent` → `pauseFor`), `GestureBarHider`, `hasUsageAccess`, and `BuildConfig.IS_PLAY` (currently `true` in this build).
- **Critical constraint**: Adding foreground tracking for screenshot capture must **never** clobber `bankApps` filtering or stop `pauseFor()` from firing immediately when a bank app opens. In addition, the screenshot capturer must explicitly skip any package in `bankApps` (and `BankPause.TRANSIENT` overlays where appropriate) and skip capture while `pausing`/`switchingOff` or while any NavGesture overlay is covering the screen.

### 8. Planned Modifications & New Components
- **Existing files to modify (minimal, surgical edits)**:
  - `app/src/main/kotlin/com/vijayyaso/navgesture/gesture/GestureModel.kt`: Add `SwipeAction.OneUi7RecentApps` (`id = "one_ui_7_recents"`) directly after `Recents` in `SwipeAction.fixed`; mark `settles = false` (or `true` if pre-open capture needs strips clear — handled directly before showing the overlay).
  - `app/src/main/kotlin/com/vijayyaso/navgesture/ui/SwipeActionPicker.kt`: Add label, `FixedSection.ACTIONS`, and distinct stacked-card tilt icon for `OneUi7RecentApps`.
  - `app/src/main/res/values/strings.xml`: Add `corner_one_ui_7_recents` ("One UI 7 Recent Apps") and minimal `recents_close_all` ("Close all").
  - `app/src/main/res/xml/accessibility_service_config.xml`: Add `android:canTakeScreenshot="true"` only (keep `canRetrieveWindowContent="false"` and `canPerformGestures="true"`).
  - `app/src/main/kotlin/com/vijayyaso/navgesture/shizuku/ShizukuManager.kt`: Add `execCommand(context, args): ShellResult` reusing the existing `shellService` binding without modifying floating-window methods or `SERVICE_VERSION` (no AIDL change required unless privileged task-restore proves it needs Binder).
  - `app/src/main/kotlin/com/vijayyaso/navgesture/service/GestureActionPerformer.kt`: Route `SwipeAction.OneUi7RecentApps` to a callback opening the independent fullscreen overlay (and trigger `onGestureAction` cleanly).
  - `app/src/main/kotlin/com/vijayyaso/navgesture/service/NavGestureAccessibilityService.kt`:
    - Own `OneUi7RecentsController` (independent of `EdgeTouchOverlay` / `SwitcherPanelOverlay`).
    - Replace `listenToBankApps()` with a combined `updateAccessibilityEventFilter()` that preserves exact Bank Pause filtering while enabling `TYPE_WINDOW_STATE_CHANGED` only when `OneUi7RecentApps` is actually assigned to at least one gesture slot or corner.
    - Pause screenshot capture when `bankApps` is foreground or when `OneUi7RecentsOverlay` is visible.
  - Existing unit test `SwipeActionTest.kt` (update round-trip / offered / icon checks for `OneUi7RecentApps`).
- **New files to create (isolated under `recents/`)**:
  - `app/src/main/kotlin/com/vijayyaso/navgesture/recents/RecentTaskRecord.kt` — Task-oriented data model keyed by `taskId` (supports multiple tasks per package).
  - `app/src/main/kotlin/com/vijayyaso/navgesture/recents/RecentsDumpsysParser.kt` — Pure-Kotlin multi-format parser for `dumpsys activity recents` (Android 11–16 / HyperOS variants), unit-testable without Robolectric.
  - `app/src/main/kotlin/com/vijayyaso/navgesture/recents/RecentTaskRepository.kt` — Shizuku-first task discovery + `UsageStatsManager` fallback + safe task restoration & `am task remove` dismissal (never force-stopping).
  - `app/src/main/kotlin/com/vijayyaso/navgesture/recents/TaskPreviewCache.kt` — Bounded task-keyed `LruCache<String, Bitmap>`, aspect-preserving downscaling, async capture orchestration via `AccessibilityService.takeScreenshot()`, `FLAG_SECURE` handling, and Bank Pause exclusion.
  - `app/src/main/kotlin/com/vijayyaso/navgesture/recents/TiltStackPhysics.kt` — Pure-Kotlin continuous velocity-based motion model (`ExponentialDecay` momentum, spring snap, card transform interpolation for X, scale, rotationY, perspective, alpha, brightness, and dock sync), unit-testable on JVM.
  - `app/src/main/kotlin/com/vijayyaso/navgesture/recents/OneUi7RecentsOverlay.kt` — Fullscreen hardware-accelerated `TYPE_ACCESSIBILITY_OVERLAY` hosting background dim/blur, overlapping 3D Tilt Stack cards (zero icons/text inside cards), synchronized bottom icon dock (icons only), minimal **Close all** pill, swipe-up dismissal, Back/outside-tap handling, and portrait/landscape inset support.
  - `app/src/main/kotlin/com/vijayyaso/navgesture/recents/OneUi7RecentsController.kt` — Orchestrates pre-open foreground capture, async task loading, preview preloading, task restoration, dismissal, Close all, and clean lifecycle teardown.
  - Pure-Kotlin JVM unit tests: `RecentsDumpsysParserTest.kt` and `TiltStackPhysicsTest.kt`.

---

## 2. User Experience & Visual Design

- **Fullscreen Native Presentation**: Occupies the entire display (`MATCH_PARENT x MATCH_PARENT`, cutout-aware, status/navigation bar insets respected, portrait & landscape responsive). No heading, no toolbar, no search bar, no hints, no app names, no package names, no task IDs, no timestamps, no stats.
- **Backdrop**: Dark translucent dim (`#A6000000`–`#BF000000`) with `FLAG_BLUR_BEHIND` / window blur on Android 12+ (API 31+) and clean translucent dim fallback on API 30 or if HyperOS disables blur.
- **3D Tilt Stack Cards**:
  - Card width ~`74–80%` of usable width (portrait) / ~`46–56%` (landscape); height ~`60–66%` of usable height; corner radius `30dp`; smooth soft elevation shadows.
  - Central card: `scale = 1.0`, `rotationY = 0°`, full brightness, top z-order.
  - Neighboring cards: partially overlapped behind center, smoothly interpolating `scale` down (`~0.86`, `0.74`...), subtle 3D `rotationY` tilt (`~14°–22°` with camera distance), dimmed brightness (`0.72` → `0.50`), and perspective depth.
  - **Strict icon rule**: **Zero** app icons inside, above, or beside preview cards. Cards show *only* the genuine task screenshot or a clean AMOLED-dark fallback card when `FLAG_SECURE`/unavailable.
- **Bottom Icon Dock**: Horizontal row directly below the card stack showing **only** the task's actual app icon (one icon per task record — duplicate Chrome tasks show two separate Chrome icons). Active icon gets a subtle elevated/scaled highlight ring; zero text labels underneath.
- **Minimal Controls**: Centered pill-shaped **Close all** button beneath the dock. Visually clean empty state (minimal subtle outline card / muted indicator) when no tasks remain.
- **Motion & Physics**:
  - One shared continuous `scrollPosition: Float` drives *both* cards and icon dock simultaneously (impossible to drift out of sync).
  - Slow drag → 1:1 finger tracking with precise control and gentle settle.
  - Medium/fast/very-fast fling → `VelocityTracker` release velocity feeds continuous exponential decay (passes multiple cards smoothly based on speed & direction), then seamlessly hands off to a critically-damped spring to snap cleanly onto the nearest task.
  - Touching down mid-deceleration immediately cancels the active animation and preserves exact visual position with zero jump. Direction reversal works instantaneously.
  - Swipe up on the center card tracks displacement & upward velocity; past threshold it animates up and fades out, removes that task, shifts neighbors inward smoothly, and removes its icon from the dock; otherwise springs back.

---

## 3. Architecture & Data Flow

```text
Gesture Strip (EdgeTouchOverlay)
        │  SwipeAction.OneUi7RecentApps ("one_ui_7_recents")
        ▼
GestureActionPerformer
        │  (independent path — bypasses SwitcherPanelOverlay)
        ▼
OneUi7RecentsController ◄──────────────────────┐
  │            │                               │
  │            ▼                               │ TYPE_WINDOW_STATE_CHANGED
  │   TaskPreviewCache                         │ (combined filter preserves
  │     • bounded taskId LruCache              │  exact Bank Pause behavior)
  │     • AccessibilityService.takeScreenshot  │
  │     • skips FLAG_SECURE, self & bankApps   │
  │                                            │
  ├──► RecentTaskRepository ◄── NavGestureAccessibilityService
  │      • Primary: ShizukuManager.execCommand(["dumpsys","activity","recents"])
  │      • Parser:  RecentsDumpsysParser (taskId-keyed, multi-task preserved)
  │      • Fallback: UsageStatsManager (no process filtering, no 8-app cap)
  │      • Restore: am start / cmd activity task bring-to-front
  │      • Remove:  am task remove <taskId> (safe, no force-stop)
  │
  └──► OneUi7RecentsOverlay (TYPE_ACCESSIBILITY_OVERLAY, hardware-accelerated View)
         • Single shared state: List<RecentTaskRecord> + scrollPosition: Float
         • TiltStackPhysics (exponential decay + spring + continuous 3D transforms)
         • Card layer (screenshots / dark fallback only — NO icons, NO labels)
         • Bottom Icon Dock (icons only — 1:1 synced with card stack)
         • Minimal "Close all" pill + Back/outside-tap dismiss
```

### Key Safeguards & Platform Reality Notes (HyperOS / Redmi Turbo 3)
1. **No screenshot capture of own overlay**: Capture runs *before* the overlay is added (or only when no NavGesture fullscreen overlay is showing) and ignores `context.packageName`.
2. **HyperOS task restoration**: Primary restore uses privileged shell `cmd activity` / `am start` targeting the task's component/task ID via Shizuku (`am task` / `startActivityFromRecents` if available); if Shizuku is unavailable, falls back to launching the activity Intent (`FLAG_ACTIVITY_NEW_TASK | FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY`).
3. **Safe Close all**: Iterates removable task IDs using `am task remove <id>` via Shizuku — **never** `am force-stop` or process killing. If Shizuku is unavailable, clears the view and clearly does not claim background processes were killed.
4. **Rate limiting & battery**: Foreground `takeScreenshot()` is debounced (~600–800 ms after app switch settle), skipped entirely when `OneUi7RecentApps` is not assigned to any gesture slot, and evicted cleanly under memory pressure (`onTrimMemory`).
5. **Back & outside tap**: Overlay listens for `KeyEvent.KEYCODE_BACK` (via focused-without-IME window flag toggled cleanly while open) and outside taps, tearing down cleanly with `FLAG_NOT_TOUCHABLE` / removal so no invisible touch-blocking window can ever remain.

---

## 4. Phased Implementation Plan

1. **Stage 2 — Action Integration**: Add `SwipeAction.OneUi7RecentApps`, strings, picker entry right under `Recents` in Phone actions, icon glyph, and `SwipeActionTest` updates. Verify compilation and action persistence.
2. **Stage 3 — Fullscreen Tilt Stack UI & Physics**: Build `RecentTaskRecord`, `TiltStackPhysics`, and `OneUi7RecentsOverlay` using sample task cards first so the 3D overlap, dark blur backdrop, strict icon-only-in-dock rule, minimal chrome, velocity-based fling physics, interruption, and dock sync are verified and tested (`TiltStackPhysicsTest`).
3. **Stage 4 — Shizuku Task Discovery & Fallback**: Add `ShizukuManager.execCommand()`, `RecentsDumpsysParser` (+ `RecentsDumpsysParserTest`), and `RecentTaskRepository` preserving multi-task apps and bypassing the 8-app cap, with `UsageStatsManager` fallback when Shizuku is unavailable.
4. **Stage 5 — Preview Capture & Caching (Bank Pause Safe)**: Add `android:canTakeScreenshot="true"` to `accessibility_service_config.xml`, build `TaskPreviewCache`, and replace `listenToBankApps()` with a combined event filter that preserves exact Bank Pause behavior and activates foreground tracking only when `OneUi7RecentApps` is assigned.
5. **Stage 6 — Task Interactions**: Wire tap-to-restore (task-ID preferred), swipe-up dismissal (`am task remove`), **Close all** pill, Back key, outside tap, and portrait/landscape resize handling inside `OneUi7RecentsController`.
6. **Stage 7 & 8 — Optimization, Regression Verification & Build**: Audit memory/bitmap recycling, blur fallback, and HyperOS window flags; run `compile_applet` and full unit test suite (`./gradlew :app:testDebugUnitTest`).
