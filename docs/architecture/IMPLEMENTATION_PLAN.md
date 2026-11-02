# Phased Implementation Plan & Quality Gates

## Document Information
- **Document Version:** 1.0
- **Status:** Approved Implementation Roadmap
- **Scope:** Modules P00 through P17

---

## 1. Implementation Phasing & Dependency Graph

The project is structured into 18 sequential, bounded modules. Each module has explicit prerequisites, deliverables, and acceptance criteria. No module may be implemented prematurely.

```
[P00 Constitution]
       │
[P01 Architecture Assessment]
       │
[P02 Foundation & Toolchain] ──────────┐
       │                               │
[P03 Domain Models & State Machine]    │
       │                               │
[P04 Camera/Encoder Spike (GATE)]      │
       │                               │
       ├───────────────────────────────┤
       │                               │
[P05 Onboarding & Permissions]  [P06 MediaStore & Metadata Layer]
       │                               │
[P07 Capability Discovery & Preview]  │
       │                               │
       └──────────────┬────────────────┘
                      │
[P08 Production Recording Engine (CORE SLICE)]
                      │
       ├──────────────┴───────────────┐
       │                              │
[P09 Telemetry & Speed Overlays] [P10 Optional Audio & Still Photo]
       │                              │
       └──────────────┬───────────────┘
                      │
[P11 Foreground Service & Notifications]
                      │
[P12 Charging Power Automation]
                      │
[P13 Library, Playback & Media Actions]
                      │
[P14 Settings, Dim Mode & Diagnostics]
                      │
[P15 Resilience, Thermals & Recovery]
                      │
[P16 End-to-End Integration & SRS Acceptance]
                      │
[P17 Release Hardening & Privacy Audit]
```

---

## 2. Module Specifications

### P00 — Project Constitution & Engineering Rules
- **Objective:** Establish repository invariants, coding standards, and workflow discipline.
- **Status:** **Completed.**

### P01 — Repository Reconnaissance and Architecture Assessment
- **Objective:** Assess greenfield repository facts, evaluate technical feasibility, define target architecture, and map requirements.
- **Status:** **Current Module (Active).**

### P02 — Android Project Foundation and Quality Gates
- **Objective:** Set up a clean, buildable Android foundation (Gradle wrapper, version catalog, Kotlin 2.0, Compose, Material 3, `:app` module, single verification command `./gradlew check`).
- **Prerequisites:** P01 approved, host JDK 17+ and Android SDK configured.
- **SRS Scope:** Foundational infrastructure.
- **Acceptance Criteria:** App compiles cleanly, placeholder Compose activity renders, baseline unit and UI smoke test pass. Zero dashcam feature code.
- **Key Risks:** Toolchain/version incompatibility between AGP, Gradle, and Kotlin.

### P03 — Domain Models, Recording State Machine, and Persistence Contracts
- **Objective:** Implement pure Kotlin domain entities (`RecordingSession`, `VideoSegment`, `RecordingConfiguration`), explicit `RecordingStateMachine`, and platform-independent repository interfaces.
- **Prerequisites:** P02 completed.
- **SRS Scope:** Domain contracts for `FR-CAM-*`, `FR-STO-*`, `FR-SYS-*`.
- **Acceptance Criteria:** 100% deterministic state transitions verified via comprehensive unit tests. Zero Android framework dependencies in `:domain`.
- **Key Risks:** Leaking Android framework classes (like `Uri` or `Context`) into domain contracts.

### P04 — Camera and Encoder Engineering Spike (MANDATORY GATE)
- **Objective:** Prove technical feasibility of burning timestamp overlays into encoded MP4 frames and clean segment finalization. Benchmark CameraX vs. Camera2 + MediaCodec + EGL.
- **Prerequisites:** P03 completed.
- **SRS Scope:** Technical risk retirement for `FR-CAM-002`, `FR-OSD-001`, `FR-STO-006`.
- **Acceptance Criteria:** Functional prototype that generates valid MP4 files with verified burned-in timestamp in video pixels; at least two consecutive playable segments produced.
- **Key Risks:** Dropped frames during OpenGL composition; segment rotation gaps; device-specific encoder crashes.

### P05 — Onboarding and Runtime Permissions
- **Objective:** Implement first-run onboarding UI and contextual permission coordinators (Camera, Notifications, Location, Audio).
- **Prerequisites:** P03 completed.
- **SRS Scope:** `FR-SET-001` through `FR-SET-005`, `FR-SET-007`, `NFR-PRIV-002`, `NFR-A11Y-001`.
- **Acceptance Criteria:** Permissions requested strictly upon user action (never unsolicited on launch); graceful degradation when location/audio are denied.

### P06 — MediaStore and Local Metadata Layer
- **Objective:** Implement scoped storage repository under `DCIM/CarDashCam`, Room database DAOs, two-phase segment publishing (`IS_PENDING`), and startup orphan reconciliation.
- **Prerequisites:** P03 completed.
- **SRS Scope:** `FR-STO-001`, `FR-STO-006`, `FR-STO-007`, `FR-STO-009`, `FR-STO-010`, `FR-LIB-003`, `NFR-SEC-001`.
- **Acceptance Criteria:** Verified MediaStore insertion, publishing, deletion, and crash-recovery reconciliation in unit and instrumented tests.

### P07 — Camera Capability Discovery and Live Preview
- **Objective:** Enumerate rear/front camera characteristics, discover supported resolutions (1080p, 720p at 30fps), and provide a Compose camera preview surface.
- **Prerequisites:** P04 spike decision, P05 permissions.
- **SRS Scope:** `FR-CAM-001`, `FR-CAM-004`, `FR-CAM-005`, `FR-CAM-008`, `NFR-PERF-001`.
- **Acceptance Criteria:** Live camera preview renders within target latency; unsupported profiles filtered out; clean lifecycle open/close on Activity pause/resume.

### P08 — Production Recording Engine and Segmentation (CORE VERTICAL SLICE)
- **Objective:** Implement the production capture pipeline integrating preview, burned-in timestamp, continuous segment rotation, hardware H.264 encoding, and safe MP4 finalization.
- **Prerequisites:** P04, P06, P07 completed.
- **SRS Scope:** `FR-CAM-002`, `FR-CAM-003`, `FR-CAM-006`, `FR-CAM-007`, `FR-OSD-001`, `FR-STO-006/007`.
- **Acceptance Criteria:** Continuous recording producing multiple consecutive, independently playable MP4 segments with burned-in timestamps. Verified in desktop VLC and Android media player.

### P09 — GPS Speed, Timestamp, and Compass Telemetry
- **Objective:** Integrate offline GNSS speed tracking, km/h and mph conversion, 5-second staleness watchdog, and optional sensor compass into the OSD frame compositor.
- **Prerequisites:** P08 completed.
- **SRS Scope:** `FR-OSD-002` through `FR-OSD-008`, `FR-SET-003`.
- **Acceptance Criteria:** Speed rendered on video frames; stale fix rendered as `Unavailable`; video continues uninterrupted when GPS fix is lost. Zero raw GPS trails persisted.

### P10 — Optional Audio and Still-Photo Capture
- **Objective:** Implement opt-in AAC audio recording (default OFF) and in-session still photo capture.
- **Prerequisites:** P08 completed.
- **SRS Scope:** `FR-AUD-001` through `FR-AUD-003`, `FR-CAM-009`.
- **Acceptance Criteria:** Audio track present only when enabled; photo capture does not interrupt or drop frames in active video segment.

### P11 — Foreground Recording Service and Notifications
- **Objective:** Wrap recording engine in an Android Foreground Service with compliant service types (`camera`, `microphone`, `location`), ongoing notification, and notification Stop action.
- **Prerequisites:** P08 completed.
- **SRS Scope:** `FR-CAM-008`, `FR-SYS-001`, `FR-SYS-002`, `FR-SYS-006`, `NFR-COMP-001`.
- **Acceptance Criteria:** Recording continues when screen is dimmed or app backgrounded; notification reflects truthful recording state; Stop action cleanly finalizes active segment.

### P12 — Charging-State Automation and Notification Fallback
- **Objective:** Implement opt-in power connection auto-start with background notification fallback, disconnect grace timer (default 30s), and debounce.
- **Prerequisites:** P11 completed.
- **SRS Scope:** `FR-PWR-001` through `FR-PWR-009`.
- **Acceptance Criteria:** Auto-starts when foreground; posts actionable notification when background; cleanly cancels shutdown if power reconnects during grace period.

### P13 — Recording Library, Playback, and Media Actions
- **Objective:** Implement local offline library UI, MP4 video player, segment metadata details, favourite/protection toggles, manual deletion, and Android Sharesheet export.
- **Prerequisites:** P06, P08 completed.
- **SRS Scope:** `FR-LIB-001` through `FR-LIB-005`, `FR-LIB-007`, `FR-STO-009`.
- **Acceptance Criteria:** Protected segments excluded from auto-delete; playback operates offline; shared files use temporary content URI grants.

### P14 — Settings, Preferences, Dim Mode, and Diagnostics
- **Objective:** Build user settings screens (DataStore), OLED screen dimming mode, and bounded local diagnostic event viewer.
- **Prerequisites:** P08, P11 completed.
- **SRS Scope:** `FR-SET-006/007`, `FR-STO-004/008`, `FR-SYS-003/004/005`, `NFR-USE`, `NFR-A11Y`.
- **Acceptance Criteria:** All settings persist across restart; screen dimming functions without requesting invasive system write settings permission.

### P15 — Reliability, Thermal Management, and Interruption Recovery
- **Objective:** Harden application against thermal escalation, low storage, low battery, camera contention, process kills, and abnormal termination.
- **Prerequisites:** P08, P11, P12 completed.
- **SRS Scope:** `FR-SYS` interruption handling, `NFR-REL-001` to `NFR-REL-004`, `NFR-THERM-001/002`.
- **Acceptance Criteria:** Thermal warning gracefully throttles optional overlays; thermal critical cleanly stops and finalizes active segment; 60-minute soak test executed.

### P16 — End-to-End Integration and SRS Acceptance Testing
- **Objective:** Execute full system acceptance test journeys against the complete SRS requirement matrix across all user workflows.
- **Prerequisites:** All prior modules completed.
- **SRS Scope:** All `AT-*` acceptance test scenarios.
- **Acceptance Criteria:** Comprehensive traceability matrix signed off; zero critical defects; verified offline operation.

### P17 — Release Hardening, Privacy Audit, and Delivery Readiness
- **Objective:** Final release audit, ProGuard/R8 verification, manifest permission audit, zero-network verification, user disclosure documentation, and internal test readiness.
- **Prerequisites:** P16 passed.
- **SRS Scope:** `NFR-OFF-001`, `NFR-PRIV-001/002`, `NFR-SEC-001/002`.
- **Acceptance Criteria:** Merged manifest contains no internet permission; zero leaks; complete release documentation package ready for distribution.

---

## 3. MVP Scope vs. Future Phases

| Feature Group | MVP Scope (In-Scope) | Future Phases (Explicitly Out of Scope) |
|:---|:---|:---|
| **Video Capture** | Forward-facing rear camera, 1080p/720p@30fps, hardware H.264 encode. | Multi-camera / dual-cam recording, 4K resolution, 60fps high-frame-rate capture. |
| **Overlays** | Burned-in date/time, GPS speed (km/h, mph), optional compass. | Custom branding logos, driving score overlays, vehicle OBD-II telemetry. |
| **Storage & Library** | Scoped storage under `DCIM/CarDashCam`, loop recording, protected footage lock. | Cloud backup / Google Drive sync, remote live-streaming, video trimming/editing. |
| **Automation** | Charging connect trigger (with notification fallback), disconnect grace timer. | AI automatic crash detection, accelerometer G-sensor impact auto-tagging. |
| **Network & Privacy** | 100% offline, zero network access, zero external SDKs. | User accounts, remote fleet management, remote access APIs. |
| **AI / ADAS** | None. | Lane Departure Warning (LDWS), Forward Collision Warning (FCWS), object recognition. |
