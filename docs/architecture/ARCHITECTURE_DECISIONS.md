# Architecture Decisions & Technical Assessment

## Document Information
- **Document Version:** 1.0
- **Status:** Approved Architecture Proposal (Pending P04 Technical Spike Gate)
- **Scope:** Android Mobile Dash Camera (Offline MVP)

---

## 1. Architectural Overview & Component Structure

The application is structured into four primary layers following Clean Architecture principles with unidirectional data flow (UDF):

```
┌────────────────────────────────────────────────────────┐
│               Presentation Layer (Compose UI)          │
│  CameraPreviewScreen | LibraryScreen | SettingsScreen  │
│  ViewModels & UI State Holders (StateFlow)             │
└──────────────────────────┬─────────────────────────────┘
                           │ Observes State / Dispatches Intents
┌──────────────────────────▼─────────────────────────────┐
│                 Domain Layer (Pure Kotlin)             │
│  RecordingStateMachine | UseCases | Domain Models      │
│  Session & Segment Entities | Repository Interfaces    │
└──────────────┬───────────────────────────┬─────────────┘
               │ Implements Contracts      │ Interacts
┌──────────────▼─────────────┐   ┌─────────▼─────────────┐
│   Data & Persistence Layer │   │ Platform & OS Service │
│  - MediaStoreRepository    │   │  - RecordingFGS       │
│  - Room Database & DAOs    │   │  - NotificationManager│
│  - DataStore Preferences   │   │  - PowerReceiver      │
└────────────────────────────┘   └─────────┬─────────────┘
                                           │ Controls
                                 ┌─────────▼─────────────┐
                                 │ Hardware & Capture    │
                                 │  - Camera Adapter     │
                                 │  - Encoder / Muxer    │
                                 │  - Frame Compositor   │
                                 │  - GNSS Speed Provider│
                                 └───────────────────────┘
```

### Component Responsibilities & Boundaries

| Component | Responsibility | Public Interface / Contract | Lifecycle Owner |
|:---|:---|:---|:---|
| **RecordingController** | Orchestrates recording sessions, segment rotation, and failure recovery. | `startRecording(trigger)`, `stopRecording(reason)`, `rotateSegment()`, `state: StateFlow<RecordingState>` | Domain / App Scope |
| **RecordingStateMachine** | Pure state transition engine ensuring only valid transitions occur. | `transition(event): Result<RecordingState>` | Pure Kotlin Domain |
| **CapturePipeline (SPIKE P04)**| Controls camera hardware, frame composition (OSD text), encoding, and MP4 muxing. | `initialize()`, `startSegment(uri)`, `stopSegment(): SegmentMetrics`, `release()` | Foreground Service |
| **RecordingForegroundService** | Enforces OS process priority, owns active capture lifecycle, publishes ongoing notification with Stop action. | Service Binder / Intent Actions (`ACTION_START`, `ACTION_STOP`) | Android System / FGS |
| **MediaStoreRepository** | Scoped storage operations under `DCIM/CarDashCam`, publishing pending files, orphan reconciliation. | `createPendingVideo()`, `publishVideo()`, `deleteAppMedia()`, `getAppRecordings()` | Data Layer (IO Dispatcher)|
| **RecordingMetadataDao** | Durable Room persistence for sessions, segments, telemetry aggregates, and diagnostic logs. | `insertSession()`, `insertSegment()`, `updateSegmentStatus()`, `getSegments()` | Room / SQLite |
| **SettingsRepository** | Local configuration persistence via Jetpack DataStore (Preferences). | `getSettings(): Flow<DashCamSettings>`, `updateSettings()` | App Scope / IO Dispatcher |
| **TelemetryProvider** | GNSS speed acquisition, m/s conversion to km/h or mph, 5-second staleness watchdog. | `observeSpeed(): Flow<SpeedSample>` | Service / Active Session |
| **PowerAutomationManager** | Listens to charging broadcasts, debounces transitions, evaluates background restrictions, and manages stop delay grace. | `observePowerEvents()`, `handlePowerConnected()` | BroadcastReceiver / App Scope|

---

## 2. Camera and Video Recording Pipeline Evaluation

### 2.1 The Core Problem
Dashcam recording requires:
1. **Pixel-Level Overlays:** Date, time, and valid speed must be burned into every encoded frame in the MP4 file (preview-only UI overlays are invalid).
2. **Continuous Segment Rotation:** Seamless transition from segment $N$ to segment $N+1$ (at 1, 3, 5, or 10-minute intervals) without dropping significant frames or stopping the camera session.
3. **Container Integrity:** Independent finalization of each MP4 file with valid header (`moov` atom). A crash or power cut in segment $N+1$ must never corrupt segment $N$.
4. **Hardware Acceleration:** Hardware H.264 (AVC) encoding at 1080p@30fps (fallback 720p@30fps).

### 2.2 Comparison Matrix

| Evaluation Criterion | Candidate A: CameraX (`VideoCapture` + `CameraEffect`) | Candidate B: Camera2 + MediaCodec + EGL + MediaMuxer |
|:---|:---|:---|
| **OSD Burn-In Capability** | Supported via `CameraEffect` / `SurfaceProcessor` (renders to an OpenGL texture before encoding). | Direct OpenGL ES 2.0/3.0 shader composition between `SurfaceTexture` and `MediaCodec.createInputSurface()`. |
| **Segment Rotation Gap** | Moderate risk: CameraX `Recorder` rotation requires closing current output and preparing the next. May incur 200–500ms frame gap or require two concurrent recorders. | Minimal gap: MediaCodec runs continuously; at segment boundary, write a keyframe (IDR), close current `MediaMuxer`, immediately open next `MediaMuxer` on next I-frame. |
| **Device Compatibility & Quirks** | Excellent: CameraX internally handles aspect ratio stretching, lens distortion, orientation fixes, and OEM driver bugs. | High maintenance: Requires custom device capability querying, color format negotiation, and manual rotation matrices. |
| **Audio Multiplexing** | Built-in audio track support in `Recorder`. | Requires manual `AudioRecord` thread, AAC `MediaCodec` encoder, and synchronization timestamps into `MediaMuxer`. |
| **Still Photo During Video** | Supported via concurrent `ImageCapture` use case on supported camera hardware levels (`LIMITED` / `FULL`). | Requires concurrent `ImageReader` surface attached to the `CameraCaptureSession`. |
| **API Complexity & Footprint** | Clean, declarative, higher-level AndroidX API. | Complex low-level pipeline (~1,500 lines of boilerplate EGL, shader, and buffer handling code). |

### 2.3 Architectural Recommendation & Mandatory Gate (P04)
- **Spike Gate Outcome (P04):** **Approved Candidate A: CameraX `VideoCapture` + `Recorder` + `CameraEffect` (`SurfaceProcessor`).**
- **Decision Rationale:** 
  1. The proof of concept successfully demonstrated that CameraX `CameraEffect.VIDEO_CAPTURE` combined with an OpenGL ES 2.0 `SurfaceProcessor` (`TimestampSurfaceProcessor`) cleanly burns dynamic date/time text directly into the video frames prior to hardware encoding.
  2. CameraX natively eliminates device-specific camera orientation bugs, resolution scaling anomalies, and sensor open/close race conditions that plagued manual Camera2 implementations.
  3. `Recorder.prepareRecording()` produces standalone, valid MP4 containers with verified `moov` atom finalization upon segment completion.
- **Production Boundary:** The domain layer continues to interact exclusively with domain contracts (`RecordingController`, `VideoSegment`), isolating the application from the underlying CameraX framework.

---

## 3. Storage Strategy & File Integrity

### 3.1 Scoped Storage Architecture (`DCIM/CarDashCam`)
- The app targets API 29+ and uses Android Scoped Storage via `MediaStore.Video.Media` and `ContentResolver`.
- No broad file access permissions (`MANAGE_EXTERNAL_STORAGE`) will ever be requested.
- Media items are placed under `DCIM/CarDashCam` using `RELATIVE_PATH = "DCIM/CarDashCam"`.

### 3.2 Two-Phase Segment Finalization
To eliminate incomplete or corrupt files:
1. **Creation:** A new media item is inserted into MediaStore with `IS_PENDING = 1` and a deterministic naming scheme:
   `DASHCAM_YYYYMMDD_HHMMSS_[suffix].mp4`.
2. **Streaming:** Video and audio frames are encoded and written into the file descriptor provided by `ContentResolver.openFileDescriptor(uri, "w")`.
3. **Segment Finalization:**
   - Muxer writes trailing sample metadata and closes the container (`moov` atom written).
   - Local validation checks that file length $> 0$ and duration matches expectation.
   - MediaStore record is updated to `IS_PENDING = 0`.
   - Room database record is updated to status `COMPLETED`.

```
[Start Segment] ──> Insert MediaStore (IS_PENDING=1) ──> Stream to FileDescriptor
                                                                  │
                                                        [Rotation / Stop]
                                                                  │
                                                                  ▼
[Complete] <── Mark Room COMPLETED <── Update (IS_PENDING=0) <── Stop Muxer & Validate
```

### 3.3 Loop Recording & Storage Eviction
- **Storage Thresholds:**
  - Warning Threshold: Storage free space $< 15\%$ or $< 3\text{ GB}$.
  - Critical Stop Threshold: Storage free space $< 5\%$ or $< 1\text{ GB}$.
- **Eviction Invariants:**
  - Deletes only app-owned video files (`IS_PROTECTED = 0` and `IS_FAVOURITE = 0`).
  - Deletes strictly from oldest to newest based on capture timestamp.
  - **Protected Footage Rule:** Never, under any condition, automatically delete a protected or favourited segment to make space for loop recording. If space is exhausted and only protected segments remain, recording must halt safely with state `INTERRUPTED_STORAGE_FULL`.

### 3.4 Recovery After Unexpected Process Termination
- On app launch, a `StorageReconciliationWorker` runs:
  - Queries MediaStore for app-owned files where `IS_PENDING = 1`.
  - Queries Room for segments marked `IN_PROGRESS`.
  - Attempts container validation. If recoverable, marks status `RECOVERED`; if unrecoverable and empty, deletes the orphaned media entry.

---

## 4. Recording State Machine & Core Contracts

The system enforces deterministic state transitions with no invalid or concurrent states:

### 4.1 States
- `IDLE`: Capture pipeline inactive; camera may be closed or in live preview.
- `STARTING`: Preflight checks passed; camera/encoder initializing; foreground service starting.
- `RECORDING`: Active video encoding to current segment file; OSD overlay active; FGS notification displaying elapsed time.
- `ROTATING`: Boundary reached; current segment finalizing; next segment initializing; capture pipeline remains open.
- `STOPPING`: User or power trigger requested stop; current segment closing and validating; FGS preparing to stop.
- `INTERRUPTED`: Session halted due to external constraint (storage full, thermal critical, camera contention).
- `ERROR`: Unrecoverable pipeline error (encoder crash, disk I/O failure).

### 4.2 Legal State Transitions

| From State | Event | Target State | Action / Side Effect |
|:---|:---|:---|:---|
| `IDLE` | `START_COMMAND` | `STARTING` | Run preflight (permissions, storage, battery), start FGS |
| `STARTING` | `PIPELINE_READY` | `RECORDING` | Open first segment, post notification, start duration timer |
| `STARTING` | `INIT_FAILED` | `ERROR` | Clean up resources, release camera, notify UI |
| `RECORDING` | `SEGMENT_LIMIT_REACHED` | `ROTATING` | Finalize segment $N$, open segment $N+1$ |
| `ROTATING` | `SEGMENT_OPENED` | `RECORDING` | Publish segment $N$ to MediaStore & Room |
| `RECORDING` | `STOP_COMMAND` | `STOPPING` | Finalize active segment, stop audio/video |
| `STOPPING` | `FINALIZATION_COMPLETE` | `IDLE` | Release camera/encoder, stop FGS, update UI |
| `RECORDING` / `ROTATING` | `STORAGE_EXHAUSTED` | `INTERRUPTED` | Finalize current segment, record diagnostic event |
| `RECORDING` / `ROTATING` | `THERMAL_CRITICAL` | `INTERRUPTED` | Emergency finalization, shut down camera to cool device |
| `ANY_ACTIVE` | `FATAL_EXCEPTION` | `ERROR` | Flush logs, release hardware, set error state |

*Idempotency Rule:* Repeated calls to `startRecording()` while already in `STARTING`, `RECORDING`, or `ROTATING` are ignored (no-op). Repeated calls to `stopRecording()` while in `STOPPING` or `IDLE` are ignored.

---

## 5. Android Lifecycle & Background Execution Constraints

### 5.1 Platform Restrictions on Background Camera Startup
- Starting with Android 11 (API 30), and strictly enforced in Android 12 (API 31) and Android 14 (API 34):
  - An app **cannot** launch a Foreground Service with type `camera` or `microphone` while the app is in the background (`ForegroundServiceStartNotAllowedException`).
  - Access to camera and microphone is cut off or prohibited when the app has no visible activity unless started from a user-initiated interaction.
- **Design Invariant:** The app will **never** claim to support guaranteed, silent background auto-start upon power connection.

### 5.2 Charging Automation Architecture
1. **Power Connected Event:** Detected via `BatteryManager.ACTION_CHARGING` or `Intent.ACTION_POWER_CONNECTED`.
2. **Evaluation:**
   - If app is in foreground and user has opted into Auto-Start: Trigger `StartRecording` immediately.
   - If app is in background or screen is off: Post an urgent, high-priority notification:
     *Title: "Vehicle Power Connected"*
     *Action: "Tap to Start Dashcam Recording"*
     Tapping launches the activity into the foreground, which then starts the camera and foreground service legally.
3. **Power Disconnected Event:**
   - Debounce brief disconnects (500ms).
   - Start configurable grace period (0s, 30s default, or 60s).
   - If power reconnects during grace period, cancel the shutdown.
   - If grace period expires, trigger `StopRecording`.

---

## 6. Privacy & Offline Architecture

- **No Network Permissions:** `android.permission.INTERNET` is omitted from `AndroidManifest.xml`. The app cannot make outbound network calls, connect to remote servers, or transmit data.
- **Zero Third-Party SDKs:** No advertising, analytics, crash reporting, or remote telemetry SDKs.
- **Location & Speed Telemetry:**
  - Location is accessed exclusively via local GPS hardware (`ACCESS_FINE_LOCATION`).
  - Raw coordinates (latitude, longitude, altitude) are never saved to disk or exported.
  - Only derived scalar values (speed in km/h or mph) are used for live frame overlays and segment aggregate statistics (e.g., average trip speed).
  - Stale speed (>5 seconds without a new GPS fix) is rendered as `Unavailable`.
- **Microphone Privacy:** Audio recording is disabled by default. The `RECORD_AUDIO` permission is requested only if the user explicitly turns on audio recording in settings.
