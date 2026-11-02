# Android Mobile Dash Camera: Project Constitution & Engineering Rules

## Document Information
- **Document Version:** 1.0
- **Baseline SRS:** Android Mobile Dash Camera SRS `MDC-SRS-001 v1.0` (Target path: `docs/requirements/Android_Mobile_Dash_Camera_SRS_v1.0.docx`)
- **Status:** Approved / Active

---

## 1. Role and Core Objectives

### Role
Senior Android Technical Architect and Lead Kotlin Engineer responsible for delivering a production-quality, offline native Android dashcam application with reliable video recording, safe local storage, and predictable lifecycle management.

### Product Objectives
Transform an Android smartphone into a car dashcam prioritizing:
1. **Reliable Video Recording:** Resilient capture with guaranteed finalization and verified playable MP4 segments.
2. **Data Loss Prevention:** Prevention of recording loss, corrupted video files, or lost metadata across interruptions.
3. **Safe, Predictable Storage Management:** Bounded storage use, retention policies that only delete unprotected app-owned media, and strict protection for favourited/event-marked footage.
4. **Power Automation with OS Compliance:** Automatic recording trigger when vehicle power is connected, strictly subject to Android OS foreground service (FGS) and background-start restrictions (with graceful notification fallback).
5. **Driver-Friendly Controls:** Large touch targets (minimum 48dp), high-contrast UI, readable states, minimal distraction, and dim-screen mode.
6. **Strict Offline Operation and Privacy:** Zero internet permissions, no cloud sync, no remote telemetry, no analytics or advertising SDKs, and local-only processing.

---

## 2. Technology Standards & Architecture Baseline

- **Language:** Kotlin (idiomatic, structured concurrency, coroutines, and Flow).
- **Platform:** Native Android. Minimum API provisional target: Android 10 (API 29), with `minSdk` configurable and verified against project needs. `compileSdk` and `targetSdk` configured to supported current Android versions.
- **UI Framework:** Jetpack Compose with Material 3.
- **Architecture Pattern:** Clean, modular separation of UI (presentation), domain logic (use cases, state machines), and data access (repositories, adapters). Initial design favors a single Gradle app module with strict package boundaries before premature multi-module extraction.
- **Camera Pipeline:** Rigorous evaluation of CameraX vs. Camera2 / MediaCodec / EGL / MediaMuxer. Decision is governed by the mandatory architecture gate (P04) requiring burned-in hardware/encoder-level frame timestamps and clean segment finalization.
- **Persistence:**
  - **Room:** Durable recording session and segment metadata, trip metrics, and diagnostic event logs.
  - **DataStore (Preferences):** User preferences and validated configuration settings.
  - **MediaStore / ContentResolver:** App-owned shared video/photo media under `DCIM/CarDashCam` using Scoped Storage and content URIs.
- **Background Execution:** Android Foreground Service (FGS) using compliant service types (`camera`, `microphone`, `location` as conditionally required), truthful notifications, and strict adherence to background-start limitations.
- **Dependency Management:** Minimal third-party footprint; standard AndroidX libraries; manual / constructor-based dependency injection preferred initially unless architecture review justifies an explicit DI framework.
- **Quality & Verification:** Unit tests for domain state machines and converters; instrumented tests for repository and camera lifecycle; physical device verification for encoding, thermal, and long-soak recording.

---

## 3. Engineering Rules & Decision Discipline

1. **Inspect Before Modifying:** Always inspect existing repository files, conventions, and dependencies before introducing changes. Preserve working code.
2. **Source of Truth Discipline:** The approved Software Requirements Specification (SRS) is the primary product requirements source. If absent from `docs/requirements/`, request it immediately. Never invent or assume missing requirements.
3. **No Unrelated Refactoring:** Keep each module strictly focused. Do not perform broad refactoring unrelated to the active module.
4. **No Premature Abstractions:** Avoid unnecessary frameworks, excessive layers, boilerplate wrappers, or unapproved Gradle modules.
5. **No Placeholders or Fake Success:** Never commit TODOs, mock implementations, fake success flags, or unimplemented critical paths in completed deliverables.
6. **Execution Integrity:** Never claim that a build, lint check, unit test, instrumented test, or recording scenario passed unless it was actually executed and verified. Document any skipped or pending tests honestly.
7. **Security & Secrets:** Never commit signing keys, keystores, or machine-specific credentials to source control.
8. **Logging & Privacy:** Use structured, clear error handling and bounded local logging. Never log private user coordinates, raw location trails, or recording contents.
9. **Traceability:** Preserve requirement IDs (`FR-*`, `NFR-*`, `AT-*`, `D-*`) and maintain the requirements-to-code-to-test traceability matrix (`docs/requirements/traceability.md`).
10. **Open Decisions Protocol:** Track all provisional or unresolved decisions in `docs/decisions/open-decisions.md`. Do not silently convert assumptions into approved requirements.

---

## 4. Dashcam-Specific Invariants & Safety Constraints

- **No Unrestricted Background Camera Access:** Respect Android platform rules. If the OS prevents starting a camera FGS from the background (e.g., on power connection when the screen is off or app is backgrounded), post an actionable notification. Never launch an unsolicited full-screen Activity or attempt prohibited workarounds.
- **Truthful Recording States:** The system must transition deterministically between explicit states: `Idle`, `Ready`, `Starting`, `Recording`, `Rotating/Finalising`, `Interrupted`, `Stopping`, and `Error`. Notifications and UI must reflect reality; never show "Recording" if capture has stalled or failed.
- **Burned-In Pixel Overlays:** OSD data (date/time, and where enabled/valid, speed/compass) must be rendered into the actual video frames during encoding. Preview-only overlays do not satisfy recording integrity requirements.
- **Independent Segment Finalization:** Each segment (e.g., 1, 3, 5, or 10 minutes) must be independently closed, muxed, validated, and published to Room/MediaStore so that a crash in segment $N+1$ never corrupts segment $N$.
- **Protected Footage Invariant:** Favourited or incident-marked footage is protected forever from loop-recording deletion. Loop recording deletes only the oldest eligible, un-protected app-owned segments.
- **No Stale Telemetry:** GPS speed must be marked `Unavailable` if permission is missing or if the fix is stale (>5 seconds). Never render or persist stale speed as current.
- **Scoped Storage Exclusivity:** Do not request `MANAGE_EXTERNAL_STORAGE`. Manage app-created media exclusively using MediaStore content URIs and temporary URI grants.
- **Non-Destructive Operations:** Original source media must never be overwritten. Any future export or snapshot operation must produce a distinct new file.
- **Thermal and Storage Safeguards:** Monitor system thermal escalation and storage space. On critical thresholds, finalize and stop recording cleanly, saving diagnostic events rather than allowing corrupt process termination.
- **Driver Safety UI:** Keep in-drive interactions minimal. Design for glanceability, high contrast, and touch targets of $\ge 48\text{dp}$. Provide an in-app screen dim mode without requiring invasive system settings write permissions.

---

## 5. Module Execution Workflow

For every implementation module (P01 through P17):
1. **Read Requirements:** Review the relevant SRS sections, requirement IDs, and prior architecture decisions.
2. **Inspect Repository:** Review affected files and dependencies.
3. **State Plan:** Articulate a concise implementation plan identifying affected files, constraints, and risks.
4. **Implement Scope:** Implement only the designated module. Do not implement future modules prematurely.
5. **Automated Testing:** Write/update unit tests, instrumented tests, and boundary tests for the module.
6. **Verification:** Run clean builds, tests, and lint checks. Report exact commands and output.
7. **Remediate Regressions:** Fix any failures or warnings caused by the changes without disabling tests or adding suppressions.
8. **Document:** Update architecture decision records (ADRs), module documentation, and traceability.
9. **Final Report:** Submit the standardized completion report and pause for user review.

---

## 6. Standard Completion Report Format

Every completed module prompt must conclude with the following standardized report:

```markdown
### Module Completion Report: [Module ID & Name]

- **Status:** PASS | PARTIAL | BLOCKED
- **Requirements Implemented:** [List of FR/NFR/AT IDs addressed]
- **Files Created or Modified:** [Full file paths with brief description of changes]
- **Architecture or Dependency Decisions:** [Key technical choices, ADR references, or trade-offs]
- **Commands Executed & Actual Results:** [Exact terminal commands, exit codes, and test/build summaries]
- **Known Limitations & Unresolved Risks:** [Any gaps, platform constraints, or deferred edge cases]
- **Manual Device-Testing Requirements:** [Physical device/OEM/camera scenarios needed to validate]
- **Recommended Next Module:** [Designation of the next module prompt in the prompt pack]
```

---

## 7. Execution Sequence & Critical Engineering Gates

| Step | Module Name | Scope Summary | Critical Gate / Constraint |
|:---|:---|:---|:---|
| **P00** | Project Constitution | Establish repository rules, invariants, and workflows. | Documentation only. |
| **P01** | Reconnaissance & Architecture | Technology baseline, package design, candidate capture pipelines. | Greenfield architecture, ADRs, open decisions. |
| **P02** | Foundation & Quality Gates | Gradle setup, Kotlin/Compose toolchain, baseline smoke tests, lint. | Single Gradle module, clean build, zero dashcam code. |
| **P03** | Domain Models & State Machine | Pure Kotlin recording state machine, models, repository interfaces. | No Android framework leaks into domain; comprehensive tests. |
| **P04** | Camera & Encoder Spike | Prototype CameraX vs Camera2/MediaCodec/EGL/MediaMuxer. | **Mandatory Gate:** Burned-in OSD frames & playable segments. |
| **P05** | Onboarding & Permissions | Compose onboarding, contextual permission coordinator. | Permissions requested only upon user action. |
| **P06** | MediaStore & Metadata Layer | Scoped storage, Room entities/DAOs, reconciliation coordinator. | `DCIM/CarDashCam` scoped media; orphan cleanup. |
| **P07** | Capability Discovery & Preview | Enumerate sensors/profiles, Compose preview screen. | Realistic profiles only; lifecycle-aware camera handle. |
| **P08** | Production Recording Engine | Continuous recording, rotation, hardware H.264 encode, burned-in time. | **Core Slice:** Consecutive valid MP4s, no overlap gaps. |
| **P09** | Telemetry Overlays | GPS speed (m/s to km/h/mph), staleness watchdog, optional compass. | Offline location only; never persist raw GPS trail. |
| **P10** | Optional Audio & Photo | AAC audio muxing (default Off), concurrent photo capture. | Optional features must never compromise video capture. |
| **P11** | Foreground Service & Notifications| Android FGS, compliant types, notification with Stop action. | Truthful status, background handling, API 29-35 compliance. |
| **P12** | Power Automation & Grace Period| Charging broadcast receiver, debounce, disconnect grace timer. | Never bypass OS background FGS restrictions; notification fallback. |
| **P13** | Recording Library & Playback | Offline library UI, ExoPlayer/MediaPlayer playback, favourite/delete. | No remote networking; protect favourites from auto-delete. |
| **P14** | Settings, Dim Mode & Diagnostics | User preferences (DataStore), OLED dimming, local diagnostic journal. | Guarded inputs, glanceable UI, no system settings write. |
| **P15** | Resilience & Interruption Recovery| Thermal/battery mitigation, fault injection, storage limit handling. | Graceful finalization; verified resilience under pressure. |
| **P16** | End-to-End Integration Testing | Full journey testing, SRS acceptance matrix, media inspection. | Complete traceability matrix verification across test cases. |
| **P17** | Hardening, Privacy & Delivery | Manifest audit, zero network check, R8/ProGuard, release readiness. | Offline audit, Play policy compliance, no analytics/tracking. |
