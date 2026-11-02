# Production Recording Engine Architecture (P05)

## 1. Overview and Responsibilities

The `ProductionRecordingEngine` serves as the core recording coordinator for the native Android dashcam application. It mediates between the camera/hardware-encoder capture stack (`CapturePipeline`), output staging storage (`OutputFileManager`), and the domain lifecycle state machine (`RecordingStateMachine`).

### Core Responsibilities
1. **Camera & Encoder Coordination**: Binds CameraX `VideoCapture<Recorder>` with hardware accelerated H.264 encoding and OpenGL ES 2.0 burned-in frame overlays (`TimestampSurfaceProcessor`).
2. **State Serialization & Invariant Enforcement**: All state mutations and asynchronous command processing are serialized via a Kotlin coroutine `Mutex`.
3. **Session Integrity & Generation Tokens**: Tracks active recording sessions with unique UUID tokens; ignores stale asynchronous completion/error callbacks from canceled or prior sessions.
4. **Staging File Lifecycle**: Records strictly to temporary staging files (`.tmp.mp4`); only promotes to production `.mp4` upon successful hardware muxer finalization and non-zero byte verification. Aborted or corrupted recordings are quarantined to `.corrupted.mp4`.
5. **UI & Service Decoupling**: Completely isolates CameraX, Surface, and MediaCodec dependencies behind clean domain contracts and a single `StateFlow<RecordingState>`.

---

## 2. Architectural Boundaries & Interfaces

```
                    ┌────────────────────────────┐
                    │ Application / Service / UI │
                    └─────────────┬──────────────┘
                                  │ RecordingEngine API
                                  ▼
                    ┌────────────────────────────┐
                    │  ProductionRecordingEngine │
                    └──────┬──────────────┬──────┘
                           │              │
           Output Staging  │              │ Hardware Abstraction
                           ▼              ▼
                ┌──────────────────┐   ┌──────────────────────────┐
                │ OutputFileManager│   │      CapturePipeline     │
                │ (.tmp.mp4 -> mp4)│   │  (CameraXCapturePipeline)│
                └──────────────────┘   └──────────────────────────┘
```

### Component Breakdown
- **`RecordingEngine`** (`app/src/main/kotlin/com/cardashcam/app/recording/RecordingEngine.kt`): Public contract exposing `state: StateFlow<RecordingState>`, `activeSession`, `activeSegment`, `startRecording()`, `stopRecording()`, `acknowledgeError()`, and `release()`.
- **`CapturePipeline`** (`app/src/main/kotlin/com/cardashcam/app/recording/CapturePipeline.kt`): Hardware abstraction interface for camera initialization, active recording, asynchronous error routing, and resource release.
- **`CameraXCapturePipeline`** (`app/src/main/kotlin/com/cardashcam/app/recording/CameraXCapturePipeline.kt`): CameraX implementation managing `ProcessCameraProvider`, `VideoCapture<Recorder>`, and `TimestampSurfaceProcessor`.
- **`OutputFileManager`** (`app/src/main/kotlin/com/cardashcam/app/recording/OutputFileManager.kt`): Manages deterministic naming (`DASHCAM_YYYYMMDD_HHMMSS_seq0_<uuid>.tmp.mp4`), validation, atomic promotion to `.mp4`, or quarantine to `.corrupted.mp4`.
- **`ProductionRecordingEngine`** (`app/src/main/kotlin/com/cardashcam/app/recording/ProductionRecordingEngine.kt`): Coordinates state transitions, mutex locking, pipeline hooks, and error propagation.

---

## 3. State Lifecycle & Concurrency Model

### State Diagram
```mermaid
stateDiagram-v2
    [*] --> Idle
    Idle --> Preparing: StartCommand(sessionId, trigger, config)
    Preparing --> Recording: PipelineReady(sessionId, segment)
    Preparing --> Stopping: StopCommand / OperationCancelled
    Preparing --> Error: InitializationFailed(sessionId, error)
    Recording --> Stopping: StopCommand(reason)
    Recording --> Error: FailureOccurred(sessionId, error)
    Stopping --> Idle: FinalizationCompleted(sessionId)
    Stopping --> Error: FailureOccurred(sessionId, error)
    Error --> Idle: AcknowledgeError
```

### Concurrency Rules
1. **Serialized Commands**: `startRecording`, `stopRecording`, and `acknowledgeError` execute sequentially via `mutex.withLock`.
2. **Never Report Premature Recording**: The engine reports `Preparing` during hardware warmup and only transitions to `Recording` once the encoder delivers the first active frame (`VideoRecordEvent.Start`).
3. **Session Generation Validation**: Every asynchronous callback carries `sessionId`. If `sessionId != activeSession?.id`, the callback is safely ignored as stale.
4. **Cancellation During Warmup**: If `stopRecording()` is requested while the engine is in `Preparing`, the pipeline is safely halted, the staging file is unlinked, and the engine returns to `Idle` without corrupting state.

---

## 4. Output-File Lifecycle & Media Integrity

| Phase | Path Pattern | Condition / Verification |
|---|---|---|
| **Staging** | `DASHCAM_<timestamp>_seq<N>_<token>.tmp.mp4` | Created when entering `Preparing`. Written by hardware muxer. |
| **Finalized** | `DASHCAM_<timestamp>_seq<N>_<token>.mp4` | Muxer flushes trailing `moov` atom cleanly AND file size > 0 bytes. Promoted via atomic rename. |
| **Quarantined** | `DASHCAM_<timestamp>_seq<N>_<token>.corrupted.mp4` | Generated if stop is called on empty/partial file or if encoder reports unrecoverable finalization failure. |
| **Discarded** | *(deleted)* | Cleanup of empty staging files when session is aborted before capture commences. |

---

## 5. Error Taxonomy & Mapping

| Failure Condition | Pipeline / OS Error | Engine Error State | Domain Result |
|---|---|---|---|
| Camera busy or in use | `CameraUnavailableException` | `RecordingError.CameraUnavailable` | `AppResult.Failure(HardwareUnavailable)` |
| Codec rejected config | `MediaCodec.CodecException` | `RecordingError.EncoderInitializationFailed` | `AppResult.Failure(HardwareUnavailable)` |
| Drive full during capture | `IOException: ENOSPC` | `RecordingError.StorageUnavailable` | `AppResult.Failure(StorageFull / StorageUnavailable)` |
| Runtime encoder crash | `VideoRecordEvent.Finalize(error)` | `RecordingError.EncoderInitializationFailed` | `RecordingState.Error` |
| Duplicate start call | Concurrent trigger | No state change | `AppResult.Failure(InvalidStateTransition)` |
| Stop called while Idle | Invalid trigger | No state change | `AppResult.Failure(InvalidStateTransition)` |

---

## 6. Device Validation Gaps

1. **Physical Sensor Contention**: Verification under Android system interrupts (incoming phone calls, Google Maps picture-in-picture, background power events).
2. **Thermal Cutoff Throttling**: Verification of graceful finalization when device thermal status transitions to `THERMAL_STATUS_CRITICAL`.
3. **Hardware Codec Differences**: Verification across Exynos, MediaTek, and Tensor chipsets where `MediaCodec` buffer latency varies during stop flushing.
