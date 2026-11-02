# Architecture Document: Main Recording Controls and Live Preview UI (P10)

## 1. Overview

The Main Recording Screen (`MainRecordingScreen`) serves as the central operational cockpit for the Android Mobile Dash Camera application. Designed specifically for in-cabin windshield mounts, it delivers an uncluttered, high-contrast, glanceable interface that minimizes cognitive load while prioritizing driver safety.

The UI is built purely with Jetpack Compose and strictly decoupled from recording business logic. The recording engine and Android foreground service remain the authoritative source of truth.

---

## 2. Automotive UX Design Principles

1. **Glanceable Status**: State indicators (`● REC`, `STANDBY`, `STOPPING`, `ERROR`) use high-contrast color tokens (Safety Red, Emerald Green, Amber Warning) with prominent iconography visible from driver arm's length.
2. **Generous Touch Targets**: All interactive elements (Start Recording, Stop Recording, Permission CTA, Navigation buttons) exceed the 48dp Android Accessibility minimum (buttons are 56dp–58dp in height with full horizontal span).
3. **Driver Safety Invariants**:
   - The UI displays an explicit footer: `SETUP BEFORE DRIVING • DO NOT INTERACT WHILE VEHICLE IS IN MOTION`.
   - Interaction during driving is actively discouraged; configuration is meant to occur prior to departure.
4. **Offline & Privacy Preserving**:
   - Zero network requests, analytics, cloud synchronization, or tracking.
   - Offline-only local storage operations.

---

## 3. UI Component Hierarchy

The screen layout is structured into three primary visual layers:

```
+-----------------------------------------------------------+
| Top Bar: App Title | Auto-Rec Pill | [Library] [Settings] |
+-----------------------------------------------------------+
|                                                           |
|                     CAMERA PREVIEW                        |
|                                                           |
|  [State Badge]                            [Storage Badge] |
|  (e.g., ● REC)                            (e.g., 44.3 GB) |
|                                                           |
|                                                           |
|                                                           |
|  [Session / Segment Tags]                 [Elapsed Timer] |
|  (SESSION: 2fa30147 | SEG #0)             (e.g., 00:17)   |
+-----------------------------------------------------------+
| [Storage / Error Warning Banner - Conditional]            |
+-----------------------------------------------------------+
| [START RECORDING (56dp)]    |   [STOP RECORDING (56dp)]   |
+-----------------------------------------------------------+
| Safety Advisory: SETUP BEFORE DRIVING...                  |
+-----------------------------------------------------------+
```

### Component Breakdown
- **[MainRecordingScreen](file:///c:/Users/rajar/Documents/DashCam/app/src/main/kotlin/com/cardashcam/app/ui/recording/MainRecordingScreen.kt)**: Root composable managing lifecycle, window flags, permission launcher, and sub-components.
- **[MainRecordingStateHolder](file:///c:/Users/rajar/Documents/DashCam/app/src/main/kotlin/com/cardashcam/app/ui/recording/MainRecordingStateHolder.kt)**: State holder managing unidirectional data flow, reacting to service state, storage metrics, and auto-recording status.
- **Viewfinder with SurfaceProvider**: CameraX `PreviewView` hosted in an `AndroidView`, attached directly to the active `CameraXCapturePipeline` preview use case.
- **High-Contrast HUD Badges**: Overlay pills with 65% opacity black backgrounds for visibility across varying daylight and night lighting conditions.
- **Elapsed Duration Display**: Large monospaced timer computing duration directly from `session.startTimestampUtc`.
- **Primary Control Bar**: Start and Stop buttons whose enabled states reflect the genuine recording engine lifecycle.

---

## 4. State Management and Service Integration

### 4.1 Truthful State Flow
The UI **never** synthesizes a recording state from button clicks. When the user taps "Start Recording":
1. `MainRecordingStateHolder.startRecording()` invokes `RecordingForegroundService.start(context)`.
2. The foreground service enters foreground execution and delegates to `ProductionRecordingEngine`.
3. The engine transitions through domain state machine states:
   `Idle` -> `Preparing` -> `Recording` -> `RotatingSegment` -> `Stopping` -> `Idle` (or `Error`).
4. The service emits `RecordingState` via `RecordingForegroundService.serviceState` (`StateFlow`).
5. `MainRecordingStateHolder` collects the state and transforms it into immutable `MainRecordingUiState`.
6. `MainRecordingScreen` recomposes cleanly.

### 4.2 Control States & Invariants
| State | Start Button | Stop Button | Timer Display | HUD Badge |
|---|---|---|---|---|
| `Idle` | **Enabled** | Disabled | Reset (00:00) | `STANDBY` (Gray) |
| `Preparing` | Disabled | Disabled | Initializing... | `PREPARING` (Amber) |
| `Recording` | Disabled | **Enabled** | Active (mm:ss) | `● REC` (Safety Red) |
| `RotatingSegment` | Disabled | **Enabled** | Active (mm:ss) | `ROTATING` (Blue) |
| `Stopping` | Disabled | Disabled | Frozen at stop | `STOPPING` (Orange) |
| `Error` | **Enabled** (Retry) | Disabled | Reset (00:00) | `ERROR` (Red) |
| `RecoveryRequired` | **Enabled** (Recover) | Disabled | Reset (00:00) | `RECOVERY` (Red) |

### 4.3 Drift-Free Elapsed Timing
Instead of a drifting periodic counter, the elapsed time is calculated dynamically:
$$\Delta t = \text{SystemClock.elapsedRealtime()} - \text{session.startTimestampUtc}$$
When the app is backgrounded, the Activity destroyed, or device rotated, re-entry immediately samples the monotonic delta, guaranteeing zero time drift.

---

## 5. Camera Preview & Permission Flow

### 5.1 Single Camera Pipeline
To prevent hardware lockups, Camera2 resource contention, or encoder buffer corruption:
- A single `ProcessCameraProvider` and `UseCaseGroup` is utilized.
- Both the `VideoCapture<Recorder>` use case and `Preview` use case are bound simultaneously during recording pipeline startup.
- If preview is detached (e.g., Activity destroyed or backgrounded), `setSurfaceProvider(null)` stops preview rendering without interrupting video encoding.
- When `MainRecordingScreen` reappears, `attachPreview(previewView)` reconnects the surface provider dynamically.

### 5.2 Permission Denial & Fallback
- `Manifest.permission.CAMERA` is checked before displaying the viewfinder.
- If permission is missing or denied:
  - An informational card is shown with rationale.
  - A prominent "Grant Camera Permission" CTA triggers `ActivityResultContracts.RequestPermission()`.
  - Recording controls remain disabled until camera permission is granted.

---

## 6. Storage Monitoring & Thresholds

Storage metrics are provided by `AndroidStorageMonitor` leveraging `StatFs` on the target recording storage directory:
- **Normal**: Storage free > 1.0 GB (`StorageWarning.NONE`).
- **Low Storage**: Storage free $\le$ 1.0 GB (`StorageWarning.LOW_STORAGE`). Displays a persistent amber warning banner:
  *"Storage is running low (< 1 GB free). Older recordings will be automatically recycled."*
- **Critical Storage**: Storage free $\le$ 200 MB (`StorageWarning.CRITICAL_STORAGE`). Displays a critical red warning banner:
  *"Storage critically low (< 200 MB free). Recording may be halted."*

---

## 7. Window & Power Management

To ensure reliable driver monitoring while parked or mounted:
- `WindowInsetsControllerCompat` and `FLAG_KEEP_SCREEN_ON` are applied to the Activity window while `MainRecordingScreen` is in the foreground.
- The screen wake lock is strictly scoped to the screen composable lifecycle via `DisposableEffect` (cleared immediately upon screen dismissal or backgrounding).
