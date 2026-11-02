# Recording State Machine Specification

## Document Information
- **Document Version:** 1.0
- **Module:** P03 — Domain Models and Recording State Machine
- **Status:** Approved / Fully Tested
- **Component:** `com.cardashcam.app.domain.statemachine.RecordingStateMachine`

---

## 1. State Model Definitions

The dashcam recording lifecycle is governed by an explicit sealed state hierarchy (`RecordingState`). Contradictory states and boolean flag combinations are strictly prohibited.

```
                  ┌───────────────┐
                  │     IDLE      │◄───────────────────────────┐
                  └───────┬───────┘                            │
             StartCommand │                                    │
                          ▼                                    │
                  ┌───────────────┐                            │
                  │   PREPARING   │                            │
                  └───────┬───────┘                            │
            PipelineReady │                                    │
                          ▼                                    │ FinalizationCompleted
                  ┌───────────────┐                            │
            ┌────►│   RECORDING   │                            │
            │     └───────┬───────┘                            │
            │ Rotate      │ StopCommand / StorageFull          │
            │ Segment     ▼                                    │
            │     ┌───────────────┐                            │
            └─────┤ROTATING_SEGMENT                             │
                  └───────┬───────┘                            │
                          │ StopCommand                        │
                          ▼                                    │
                  ┌───────────────┐                            │
                  │   STOPPING    ├────────────────────────────┘
                  └───────┬───────┘
                          │ Failure
                          ▼
                  ┌───────────────┐
                  │     ERROR     ├─────────► (Acknowledge) ──► IDLE
                  └───────────────┘
```

| State | Responsibility & Invariants | Payload / Metadata |
|:---|:---|:---|
| `Idle` | Inactive baseline. No capture session running. Camera is unallocated or in passive preview. | None |
| `Preparing` | Preflight checks in progress; foreground service initiating; hardware pipeline allocating buffers. | `session: RecordingSession`, `trigger: RecordingTrigger` |
| `Recording` | Hardware encoder and camera streaming frames to active segment file. OSD overlay active. | `session: RecordingSession`, `activeSegment: VideoSegment` |
| `RotatingSegment` | Current segment finalizing; next segment initializing; capture pipeline remains open. | `session: RecordingSession`, `finalizingSegment: VideoSegment`, `nextSequenceNumber: Int` |
| `Stopping` | Final segment closing; trailing container `moov` atom writing; Room metadata committing. | `session: RecordingSession`, `finalizingSegment: VideoSegment?`, `reason: StopReason` |
| `Error` | Unrecoverable pipeline error or thermal/storage stop. | `previousSession: RecordingSession?`, `error: RecordingError`, `isRecoverable: Boolean` |
| `RecoveryRequired` | Startup reconciliation detected unfinalized/orphaned media requiring repair before capture. | `orphanedSessionId: String`, `reason: String` |

---

## 2. Transition Matrix & Side Effects

| Current State | Event | Target State | Domain Side Effect | Invariant / Validation Rule |
|:---|:---|:---|:---|:---|
| `Idle` | `StartCommand` | `Preparing` | `StartPipeline(session)` | Validates configuration bounds (FPS 15-60, duration 1, 3, 5, 10 min). |
| `Idle` | `StartCommand` *(invalid config)* | `Error` | None | Rejects unsupported config before allocating hardware. |
| `Preparing` | `PipelineReady` | `Recording` | `NotifyRecordingStarted` | Must match `session.id`; increments session segment count to 1. |
| `Preparing` | `InitializationFailed` | `Error` | `AbortPreparation(sessionId)` | Releases any partially allocated camera/service resources. |
| `Preparing` | `StopCommand` | `Stopping` | `AbortPreparation(sessionId)` | Handles stop request issued before pipeline finishes starting. |
| `Recording` | `RotateSegmentCommand` | `RotatingSegment` | `RotateOutput` | Marks active segment as `FINALIZING`; prepares next sequence number. |
| `RotatingSegment` | `SegmentRotated` | `Recording` | `PublishFinalizedSegment` | Verifies `sessionId`; commits previous segment to storage; advances sequence. |
| `Recording` | `StopCommand` | `Stopping` | `FinalizeActiveSegment` | Marks segment `FINALIZING`; initiates muxer close. |
| `RotatingSegment` | `StopCommand` | `Stopping` | `FinalizeActiveSegment` | Cleanly transitions active rotation into shutdown. |
| `Stopping` | `FinalizationCompleted` | `Idle` | `NotifyRecordingStopped` | Confirms all I/O completed; resets controller to `Idle`. |
| `Recording` / `Rotating` | `FailureOccurred` | `Error` | `EmergencyShutdown` | Stops muxer safely to preserve already encoded frames; cools down camera. |
| `Error` | `AcknowledgeError` | `Idle` | None | Clears error state back to clean baseline. |
| `RecoveryRequired`| `RecoveryCompleted` | `Idle` | None | Allows normal operations after startup reconciliation. |

---

## 3. Illegal Transitions & Idempotency Rules

The state machine deterministically rejects any unexpected event with `TransitionResult.Rejected`, preserving the current state without side effects:

1. **Duplicate Start Protection:**
   - Attempting `StartCommand` while in `Preparing`, `Recording`, or `RotatingSegment` is rejected. It will not spawn duplicate recording sessions or allocate competing camera instances.
2. **Duplicate Stop Protection:**
   - Attempting `StopCommand` while in `Stopping` or `Idle` is rejected. Prevents multiple muxer close calls or duplicate database updates.
3. **Stale Asynchronous Callbacks:**
   - Callbacks (`PipelineReady`, `SegmentRotated`, `FinalizationCompleted`, `FailureOccurred`) carry the initiating `sessionId`. If the callback's `sessionId` does not match the active session, it is dropped as stale.
4. **Late Initialization Callbacks:**
   - If user cancels recording during `Preparing` (`Preparing -> Stopping`), any subsequent `PipelineReady` callback arriving from the camera hardware is rejected and will not revive the cancelled session.
5. **No Direct Idle -> Recording:**
   - `Recording` state can only be reached through `Preparing -> PipelineReady`. The UI is physically incapable of reporting "Recording" on premature command issuance.
