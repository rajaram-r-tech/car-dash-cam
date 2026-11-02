# Domain Models & Architecture Contracts

## Document Information
- **Document Version:** 1.0
- **Module:** P03 — Domain Models and Recording State Machine
- **Status:** Approved / Fully Implemented
- **Layer:** Domain (`com.cardashcam.app.domain`)

---

## 1. Domain Models Summary

All domain models are immutable Kotlin data structures located under `com.cardashcam.app.domain.models`. They contain zero references to Android framework classes (`android.os.*`, `android.net.Uri`, `android.content.Context`).

### 1.1 `RecordingSession`
- Represents a discrete recording session from activation to shutdown.
- **Fields:**
  - `id: String`: Stable UUID identifying the session.
  - `startTimestampUtc: Long`: UTC epoch timestamp when session was initialized.
  - `endTimestampUtc: Long?`: UTC epoch timestamp when session finalized (null while active).
  - `trigger: RecordingTrigger`: Initiation source (`MANUAL` or `POWER_CONNECTED`).
  - `configuration: RecordingConfiguration`: Immutable snapshot of parameters used during capture.
  - `segmentCount: Int`: Total count of segments produced in this session.
  - `failureInfo: RecordingError?`: Terminal failure details, if session ended abnormally.

### 1.2 `VideoSegment`
- Represents an individual video file segment within a session.
- **Fields:**
  - `id: String`: Stable UUID identifying the segment file.
  - `sessionId: String`: References the parent `RecordingSession`.
  - `sequenceNumber: Int`: Strictly monotonic sequence number (1, 2, 3...) within the session.
  - `startTimestampUtc: Long`: Capture start timestamp in UTC epoch milliseconds.
  - `endTimestampUtc: Long?`: Finalization timestamp in UTC epoch milliseconds.
  - `mediaLocation: String?`: Relative storage reference (e.g., relative path under `DCIM/CarDashCam`).
  - `status: SegmentStatus`: Lifecycle status (`IN_PROGRESS`, `FINALIZING`, `COMPLETED`, `CORRUPTED`, `RECOVERED`).
  - `fileSizeBytes: Long`: Exact byte length of the finalized MP4 file.
  - `durationMs: Long`: Verified media duration in milliseconds.
  - `isProtected: Boolean`: Flag marking clip as favourited / locked against loop deletion.

### 1.3 `RecordingConfiguration`
- Validated parameter set for video capture.
- **Fields:** `resolution: VideoResolution` (1080p, 720p), `frameRate: Int` (15-60 fps, default 30), `segmentDurationMinutes: Int` (1, 3, 5, 10 min, default 3), `isAudioEnabled: Boolean` (default false), `overlays: OverlayConfiguration`.
- **Validation:** Self-validates bounds and returns `AppResult.Failure` on illegal parameters.

### 1.4 `RecordingError`
- Strongly-typed domain error hierarchy covering all operational failure modes:
  - `PermissionMissing`, `CameraUnavailable`, `EncoderInitializationFailed`, `StorageUnavailable`, `StorageExhausted`, `SegmentFinalizationFailed`, `RecordingInterrupted`, `UnsupportedConfiguration`, `InvalidStateTransition`, `ThermalCritical`, `StaleCallback`, `Unknown`.

---

## 2. Interface Contracts & Responsibilities

### 2.1 `RecordingController` (`com.cardashcam.app.domain.contracts`)
The primary interface exposed to the Presentation Layer (UI ViewModels) and Background Services:
- `val state: StateFlow<RecordingState>`: Observable, immutable recording state stream.
- `val activeSession: RecordingSession?`: Currently active recording session snapshot.
- `suspend fun startRecording(trigger, config): AppResult<RecordingSession>`: Requests capture initiation.
- `suspend fun stopRecording(reason): AppResult<Unit>`: Requests graceful session termination.
- `suspend fun rotateSegment(): AppResult<Unit>`: Triggers segment rotation.
- `suspend fun protectActiveSegment(): AppResult<Unit>`: Locks active segment against auto-deletion.
- `suspend fun handlePipelineEvent(event): AppResult<Unit>`: Receives hardware and timer events.
- `suspend fun acknowledgeError(): AppResult<Unit>`: Resets from `Error` state to `Idle`.

### 2.2 `RecordingMetadataRepository` (`com.cardashcam.app.domain.contracts`)
Contract for durable persistence:
- Encapsulates Room DAOs and database writes.
- Provides atomic session and segment commits without leaking database entities to domain logic.

### 2.3 `StoragePolicy` (`com.cardashcam.app.domain.contracts`)
Governs storage retention and loop recording eviction:
- `isEligibleForAutoDelete(segment: VideoSegment): Boolean`: Evaluates whether a segment can be deleted when storage runs low.
- **Invariant:** Returns `false` for any segment where `isProtected == true`.

---

## 3. Core Lifecycle Invariants

1. **Single Session Ownership:** At most one active recording session may own the camera and encoder pipeline at any time.
2. **Truthful State Representation:** `RecordingState.Recording` strictly indicates that the hardware pipeline is actively encoding frames.
3. **Protected Footage Immunity:** Favourited or protected footage is immune from automatic loop-recording deletion.
4. **Independent Finalization:** Segment $N$ is completely closed and validated before segment $N+1$ is promoted to active.
5. **Session Isolation:** Callbacks from older, cancelled, or terminated sessions cannot mutate the active session state.
6. **Monotonic Sequences:** Segment sequence numbers are unique, gapless, and strictly monotonic within a session.
7. **Idempotent Controls:** Repeated start or stop commands never create duplicate sessions or orphan files.

---

## 4. Dependencies on Future Modules

- **Module P04 (Camera/Encoder Spike):** Will implement the hardware side of `DomainSideEffect.StartPipeline`, `RotateOutput`, and `FinalizeActiveSegment`, verifying burned-in timestamps and segment rotation gap metrics.
- **Module P06 (MediaStore & Local Metadata Layer):** Will implement `RecordingMetadataRepository` using Room and scoped storage.
- **Module P08 (Production Recording Engine):** Will bind the `RecordingCoordinator` to the real camera and encoder lifecycle.
