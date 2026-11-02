# Requirement Traceability Matrix

## Document Information
- **Document Version:** 1.0
- **Baseline SRS Reference:** Android Mobile Dash Camera SRS `MDC-SRS-001 v1.0`
- **Status:** Baseline Established (Pending direct verification against physical SRS file upon provision)

---

## 1. Traceability Summary

The requirements below have been extracted from the approved Antigravity Implementation Prompt Pack (`Android_Mobile_Dash_Camera_Antigravity_Prompt_Pack.docx`).
Each requirement is mapped to its target architectural component, planned implementation module, and verification strategy.

> [!NOTE]
> Until `Android_Mobile_Dash_Camera_SRS_v1.0.docx` is provided in `docs/requirements/`, the definitions and IDs below reflect the verified prompt pack specification. Any requirement whose detailed clause cannot be cross-referenced against the physical SRS file is flagged as **Provisional Verification**.

---

## 2. Traceability Matrix

### Functional Requirements (FR)

| Requirement ID | Requirement Scope Summary | Architecture Component | Module | Verification Method | Status |
|:---|:---|:---|:---|:---|:---|
| **FR-CAM-001** | Rear camera enumeration & selection default | `camera.CameraManagerAdapter` | P07 | Unit & Camera Instrumentation Test | Mapped |
| **FR-CAM-002** | Hardware H.264/AVC 1080p/720p@30fps video capture | `camera.CapturePipeline` | P08 | MediaInspector, VLC & ExoPlayer test | Mapped |
| **FR-CAM-003** | Continuous segment rotation (1, 3, 5, 10 min) | `domain.RecordingController` | P08 | Multi-segment continuous soak test | Mapped |
| **FR-CAM-004** | Capability discovery (supported sizes & fps) | `camera.CameraCapabilityRepository` | P07 | Unit & Device CameraCharacteristics test | Mapped |
| **FR-CAM-005** | Fallback to 720p when 1080p is unsupported | `camera.CameraCapabilityRepository` | P07 | Unit test with mocked capabilities | Mapped |
| **FR-CAM-006** | Configuration snapshot stored with recording session | `domain.RecordingSession` | P08 | Room DAO integration test | Mapped |
| **FR-CAM-007** | Non-overlapping segment transition & zero file corruption | `camera.MediaMuxerWrapper` | P08 | Container inspection & transition timing | Mapped |
| **FR-CAM-008** | Lifecycle handling across activity pause/resume | `service.RecordingForegroundService` | P07, P11 | Activity recreation & lifecycle tests | Mapped |
| **FR-CAM-009** | Concurrent still-photo capture during active recording | `camera.StillPhotoCaptureAdapter` | P10 | Photo capture during recording soak test | Mapped |
| **FR-OSD-001** | Burned-in date/time timestamp on encoded video frames | `camera.FrameCompositor` | P04, P08 | Pixel inspection of saved MP4 frames | Mapped |
| **FR-OSD-002** | GPS speed acquisition from GNSS hardware | `telemetry.LocationSpeedProvider` | P09 | Unit test with fake FusedLocationClient | Mapped |
| **FR-OSD-003** | Unit conversion (m/s to km/h and mph) | `telemetry.SpeedFormatter` | P09 | Pure Kotlin unit tests | Mapped |
| **FR-OSD-004** | 5-second GPS staleness watchdog (render Unavailable) | `telemetry.LocationSpeedProvider` | P09 | Virtual time unit tests (Coroutines) | Mapped |
| **FR-OSD-005** | Video recording continues uninterrupted if GPS lost | `domain.RecordingController` | P09 | Fault-injection test (kill location provider)| Mapped |
| **FR-OSD-006** | Optional compass heading display | `telemetry.SensorCompassProvider` | P09 | Orientation sensor unit test | Mapped |
| **FR-OSD-007** | OSD layout safe margins and legibility | `camera.FrameCompositor` | P09 | Visual frame inspection across resolutions | Mapped |
| **FR-OSD-008** | Timezone and rollover consistency | `telemetry.TimestampFormatter` | P09, P14 | Unit tests across UTC/local time offsets | Mapped |
| **FR-AUD-001** | AAC audio capture toggle (Default: OFF) | `data.preferences.SettingsRepository` | P10 | Unit test verifying default preference | Mapped |
| **FR-AUD-002** | Contextual `RECORD_AUDIO` permission request | `ui.permissions.PermissionCoordinator` | P05, P10 | UI permission request verification | Mapped |
| **FR-AUD-003** | Fallback to video-only if audio capture fails | `camera.CapturePipeline` | P10 | Audio hardware failure injection test | Mapped |
| **FR-PWR-001** | Charging auto-start toggle (Default: OFF) | `data.preferences.SettingsRepository` | P12 | Unit test verifying default preference | Mapped |
| **FR-PWR-002** | Power connected broadcast observation | `receiver.PowerConnectionReceiver` | P12 | BroadcastReceiver intent tests | Mapped |
| **FR-PWR-003** | Power event debouncing (ignore brief fluctuations) | `receiver.PowerAutomationManager` | P12 | Coroutine debounce unit test | Mapped |
| **FR-PWR-004** | Background FGS restriction check & notification fallback | `receiver.PowerAutomationManager` | P12 | Simulated background start test | Mapped |
| **FR-PWR-005** | Disconnect shutdown delay (0s, 30s default, 60s) | `receiver.PowerAutomationManager` | P12, P14 | Virtual time grace period unit test | Mapped |
| **FR-PWR-006** | Cancellation of shutdown if power reconnects during grace | `receiver.PowerAutomationManager` | P12 | State cancellation unit test | Mapped |
| **FR-PWR-007** | Clean finalization of active segment on shutdown | `domain.RecordingController` | P12 | Muxer stop & Room update verification | Mapped |
| **FR-PWR-008** | Manual start/stop always overrides auto-power state | `domain.RecordingController` | P12 | Priority matrix unit test | Mapped |
| **FR-PWR-009** | Safe handling of reboot and cold process restart | `receiver.BootCompletedReceiver` | P12 | Cold-start reconciliation test | Mapped |
| **FR-STO-001** | App-owned storage under `DCIM/CarDashCam` | `data.media.MediaStoreRepository` | P06 | Scoped storage content URI tests | Mapped |
| **FR-STO-004** | Storage reserve thresholds (warning & critical stop) | `data.media.StorageMonitor` | P14, P15 | Disk space boundary tests | Mapped |
| **FR-STO-005** | Emergency finalization on storage exhaustion | `domain.RecordingController` | P15 | Storage full fault injection test | Mapped |
| **FR-STO-006** | Two-phase segment publishing (`IS_PENDING = 1 -> 0`) | `data.media.MediaStoreRepository` | P06, P08 | ContentResolver pending flag verification | Mapped |
| **FR-STO-007** | Independent MP4 container finalization | `camera.MediaMuxerWrapper` | P06, P08 | Moov atom validation test | Mapped |
| **FR-STO-008** | Oldest-first loop recording eviction | `data.media.StorageCleaner` | P14, P15 | Deletion ordering unit tests | Mapped |
| **FR-STO-009** | Protection invariant: Never auto-delete protected footage | `data.media.StorageCleaner` | P06, P13 | Protected clip eviction immunity test | Mapped |
| **FR-STO-010** | Startup reconciliation of orphaned pending files | `data.media.StorageReconciler` | P06 | Crash recovery integration test | Mapped |
| **FR-LIB-001** | Recording library grouped by date and time | `ui.library.LibraryViewModel` | P13 | Compose UI and ViewModel tests | Mapped |
| **FR-LIB-002** | Local offline MP4 playback (ExoPlayer/MediaPlayer) | `ui.player.VideoPlayerComposable` | P13 | Offline video playback verification | Mapped |
| **FR-LIB-003** | Display accurate segment metadata (duration, size, speed) | `ui.library.SegmentDetailsDialog` | P06, P13 | Room vs. UI metadata equality test | Mapped |
| **FR-LIB-004** | Toggle favourite / protect status | `domain.ProtectSegmentUseCase` | P13 | Persistence toggle unit test | Mapped |
| **FR-LIB-005** | Safe manual deletion of app-owned recording | `domain.DeleteRecordingUseCase` | P13 | MediaStore delete & Room purge test | Mapped |
| **FR-LIB-007** | Android Sharesheet export via temporary content URI grant | `ui.library.MediaShareHelper` | P13 | Intent.ACTION_SEND content grant test | Mapped |
| **FR-SET-001** | First-run onboarding workflow | `ui.onboarding.OnboardingScreen` | P05 | UI navigation and completion flag test | Mapped |
| **FR-SET-002** | Explain local-only/offline operation & privacy | `ui.onboarding.OnboardingScreen` | P05 | UI copy verification | Mapped |
| **FR-SET-003** | Contextual runtime permission education | `ui.permissions.PermissionDialog` | P05, P09 | Dialog trigger verification | Mapped |
| **FR-SET-004** | Handle permission denied and "Don't ask again" | `ui.permissions.PermissionCoordinator` | P05 | Denied state routing test | Mapped |
| **FR-SET-005** | Persist onboarding completion state | `data.preferences.SettingsRepository` | P05 | DataStore read/write test | Mapped |
| **FR-SET-006** | Settings configuration for resolution, segment length | `ui.settings.SettingsScreen` | P14 | Preference change persistence tests | Mapped |
| **FR-SET-007** | Glanceable driver UI with $\ge 48\text{dp}$ touch targets | `ui.theme.Dimensions` | P05, P14 | Accessibility inspection / UI tests | Mapped |
| **FR-SYS-001** | Foreground Service with type `camera`, `location`, `mic` | `service.RecordingForegroundService` | P11 | Merged manifest & FGS start tests | Mapped |
| **FR-SYS-002** | Persistent notification with truthful recording state | `service.DashCamNotificationManager` | P11 | Notification content & channel test | Mapped |
| **FR-SYS-003** | In-app screen dim mode (OLED energy saving) | `ui.camera.ScreenDimOverlay` | P14 | Alpha overlay render test | Mapped |
| **FR-SYS-004** | Diagnostics screen (camera, GPS, storage, battery) | `ui.diagnostics.DiagnosticsViewModel` | P14 | System state aggregation tests | Mapped |
| **FR-SYS-005** | Bounded local diagnostic event log | `data.database.DiagnosticEventDao` | P14 | FIFO ring-buffer DAO test | Mapped |
| **FR-SYS-006** | Graceful finalization on process termination / task remove | `service.RecordingForegroundService` | P08, P11 | onTaskRemoved lifecycle test | Mapped |

---

### Non-Functional Requirements (NFR)

| Requirement ID | Requirement Scope Summary | Architecture Component | Module | Verification Method | Status |
|:---|:---|:---|:---|:---|:---|
| **NFR-OFF-001** | 100% Offline operation (Zero internet permission) | Merged Manifest & Build Configuration | P02, P17 | Manifest permission audit & airplane mode test | Mapped |
| **NFR-PRIV-001**| Zero telemetry, advertising, analytics, or cloud SDKs | Dependency Catalog (`libs.versions.toml`) | P02, P17 | Dependency graph inspection | Mapped |
| **NFR-PRIV-002**| No raw GPS coordinate persistence (only speed aggregates)| `telemetry.LocationSpeedProvider` | P05, P09, P17| SQLite database schema & Room audit | Mapped |
| **NFR-SEC-001** | Scoped storage exclusivity (No `MANAGE_EXTERNAL_STORAGE`)| `data.media.MediaStoreRepository` | P06, P17 | Manifest & Scoped Storage audit | Mapped |
| **NFR-SEC-002** | Temporary URI grants for inter-app sharing (No `file://`) | `ui.library.MediaShareHelper` | P06, P17 | FileProvider & Content URI verification | Mapped |
| **NFR-PERF-001**| Preview display within target latency upon launch | `ui.camera.CameraPreviewScreen` | P07 | Cold-start preview timing measurement | Mapped |
| **NFR-PERF-002**| First encoded frame generated within 5 seconds of Start | `camera.CapturePipeline` | P08 | Pipeline initialization benchmark | Mapped |
| **NFR-PERF-003**| Sustained 30fps hardware encoding without frame drop | `camera.MediaCodecEncoder` | P08 | Frame interval & drop rate counter | Mapped |
| **NFR-PERF-004**| Minimal segment boundary transition gap | `camera.MediaMuxerWrapper` | P08 | Inter-segment timestamp delta analysis | Mapped |
| **NFR-REL-001** | Independent segment finalization (crash in $N+1$ safe) | `camera.MediaMuxerWrapper` | P08, P15 | Simulated kill after segment rotation | Mapped |
| **NFR-REL-002** | Deterministic state machine (zero invalid transitions) | `domain.RecordingStateMachine` | P03, P08 | Exhaustive state transition permutation tests | Mapped |
| **NFR-REL-003** | Startup reconciliation of broken/pending media items | `data.media.StorageReconciler` | P06, P15 | Crash injection & startup audit | Mapped |
| **NFR-REL-004** | Continuous 60-minute capture without crash or leak | Complete System | P08, P15, P16| 60-minute soak test on physical reference device | Mapped |
| **NFR-THERM-001**| Thermal warning monitoring & graceful workload reduction | `service.ThermalManager` | P15 | Android PowerManager thermal listener test | Mapped |
| **NFR-THERM-002**| Thermal critical emergency finalization and shutdown | `domain.RecordingController` | P15 | Injected thermal status critical test | Mapped |
| **NFR-BAT-001** | Low battery safe finalization | `receiver.BatteryLevelReceiver` | P15 | Battery low broadcast injection test | Mapped |
| **NFR-COMP-001**| Android 10 (API 29) through Android 15 (API 35) compatibility | Whole App / Manifest | P02, P11, P16| Multi-API emulator and physical device matrix | Mapped |
| **NFR-A11Y-001**| Accessibility compliance (TalkBack, 48dp touch targets) | Compose UI Components | P05, P14, P16| Accessibility scanner & TalkBack navigation | Mapped |
| **NFR-USE** | Glanceable high-contrast driver UI with dimming | Compose Theme & Layouts | P14, P16 | Visual inspection & high-contrast testing | Mapped |

---

## 3. Acceptance Test Journeys (AT)

| Test ID | Journey Description | Planned Verification Module |
|:---|:---|:---|
| **AT-001** | Clean installation, onboarding flow, and default preference verification | P05, P16 |
| **AT-002** | Manual start/stop recording with verified burned-in timestamp on MP4 | P08, P16 |
| **AT-003** | Continuous segment rotation across 3 consecutive 1-minute segments | P08, P16 |
| **AT-004** | GPS speed acquisition, km/h to mph conversion, and 5s staleness timeout | P09, P16 |
| **AT-005** | Optional AAC audio recording enabled vs. disabled track inspection | P10, P16 |
| **AT-006** | Charging auto-start in foreground vs. actionable notification in background | P12, P16 |
| **AT-007** | Disconnect power grace period countdown and reconnection cancellation | P12, P16 |
| **AT-008** | Background capture with ongoing notification and notification Stop action | P11, P16 |
| **AT-009** | Offline library playback, metadata accuracy, and sharesheet export | P13, P16 |
| **AT-010** | Loop recording auto-deletion of oldest clip while protecting favourite clip | P06, P13, P16 |
| **AT-011** | Storage exhaustion critical stop and emergency finalization | P15, P16 |
| **AT-012** | Thermal critical status emergency finalization and camera release | P15, P16 |
| **AT-013** | Process termination recovery and orphaned pending file reconciliation | P06, P15, P16 |
| **AT-014** | Complete offline operation verification in Airplane Mode | P16, P17 |
| **AT-015** | Continuous 60-minute capture test on physical reference hardware | P15, P16 |
