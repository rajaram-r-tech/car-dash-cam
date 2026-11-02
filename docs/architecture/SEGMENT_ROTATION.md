# Segment Rotation and MP4 Finalization Architecture (P06)

## 1. Overview and Rotation Strategy

The Android Mobile Dash Camera application records video continuously across discrete, fixed-length MP4 segments. Continuous recording prevents catastrophic data loss: in the event of an unexpected crash, battery exhaustion, or physical shock, only the active segment is exposed to truncation, while all previously rotated segments remain fully finalized, valid, and playable.

### Default Duration and Configuration
- **Default Segment Duration**: 180 seconds (3 minutes), aligned with dashcam industry standards and flash storage block efficiency.
- **Configurable Range**: 60, 180, 300, 600 seconds (1, 3, 5, 10 minutes) for production drives; positive integer seconds in unit/integration environments.
- **Independence**: Managed by `RecordingConfiguration` and domain contracts, entirely isolated from Android UI or charging detection layers.

---

## 2. Rotation Lifecycle & State Machine Transitions

Segment rotation follows the deterministic P03 state machine:

```mermaid
stateDiagram-v2
    [*] --> Idle
    Idle --> Preparing: StartCommand(seq 0)
    Preparing --> Recording: PipelineReady(segment 0)
    
    state Recording {
        [*] --> StreamingFrames
    }
    
    Recording --> RotatingSegment: RotateSegmentCommand(timer / explicit)
    
    state RotatingSegment {
        [*] --> PrecreateNextStaging
        PrecreateNextStaging --> StopMuxerOutgoing
        StopMuxerOutgoing --> FinalizeOutgoing
        FinalizeOutgoing --> StartMuxerNext
    }
    
    RotatingSegment --> Recording: SegmentRotated(nextSegment, finalizedSegment)
    RotatingSegment --> Stopping: StopCommand
    RotatingSegment --> Error: Storage / Codec / Finalization Error
    
    Recording --> Stopping: StopCommand
    Stopping --> Idle: FinalizationCompleted
```

### Rotation Phasing
1. **Transition to `RotatingSegment`**: State machine transitions from `Recording` to `RotatingSegment(session, finalizingSegment, nextSeq)`. Mutex serialization ensures no concurrent rotation or duplicate commands can execute.
2. **Pre-Create Next Staging File**: `OutputFileManager` allocates `DASHCAM_<timestamp>_seq<N>_<uuid>.tmp.mp4`. If disk storage is full or path creation fails, outgoing capture is safely terminated and quarantined without corrupting previous footage.
3. **Stop & Muxer Flush Outgoing**: `CapturePipeline.stopCapture()` halts hardware recording on the active segment, flushes media tracks, and writes the trailing `moov` atom.
4. **Validation & Promotion**: `OutputFileManager.finalizeFile` verifies that `fileSizeBytes > 0` and is marked successful. The file is atomically renamed to `DASHCAM_<timestamp>_seq<N>_<uuid>.mp4`. Corrupted outputs are quarantined to `.corrupted.mp4`.
5. **Start Next Segment**: `CapturePipeline.startCapture()` binds to the new staging file.
6. **Continuation & Publication**: State machine emits `SegmentRotated` returning to `Recording`. The finalized segment metadata is published via `finalizedSegments: SharedFlow<VideoSegment>`, and the next rotation timer is scheduled.

---

## 3. Timing Semantics & Measured Inter-Segment Gap

### Controlled Stop-Finalize-Start Sequence
Because CameraX `VideoCapture<Recorder>` binds a single `Recording` instance to a single `FileOutputOptions` destination, seamless gapless encoder rollover is not natively supported without stopping the active recording and instantiating the next recording session.

### Expected & Measured Inter-Segment Gap
- **Architecture Sequence**: `recording.stop()` $\rightarrow$ muxer flush & file close $\rightarrow$ `recorder.prepareRecording(...).start(...)`.
- **Expected Gap**: Approximately **150ms – 400ms** on modern Android devices, primarily attributed to MediaMuxer stop/flush latency and Surface synchronization.
- **Physical Validation Note**: Because physical device testing was not available (0 ADB devices connected), the gap has not yet been physically measured with high-speed camera timestamps on silicon. Hardware-specific benchmarks will be conducted during field testing.
- **Continuity Guarantee**: Audio/video timestamps across files maintain strict monotonically increasing timestamps.

---

## 4. File Naming, Numbering, and Directory Layout

| Segment Index | Staging Path Pattern | Finalized Production Path Pattern |
|:---:|---|---|
| 0 | `DASHCAM_20261102_150000_seq0_a1b2c3.tmp.mp4` | `DASHCAM_20261102_150000_seq0_a1b2c3.mp4` |
| 1 | `DASHCAM_20261102_150300_seq1_d4e5f6.tmp.mp4` | `DASHCAM_20261102_150300_seq1_d4e5f6.mp4` |
| 2 | `DASHCAM_20261102_150600_seq2_g7h8i9.tmp.mp4` | `DASHCAM_20261102_150600_seq2_g7h8i9.mp4` |

- **Monotonic Sequence Numbers**: Start at `0` for the initial segment and increment by 1 for each rotated segment.
- **Collision Protection**: Each file incorporates an epoch timestamp and a unique pseudo-random generation token (`UUID.randomUUID().toString().take(6)`).

---

## 5. Failure Handling Matrix

| Failure Mode | Detection Point | Engine Action | Resulting State |
|---|---|---|---|
| **Timer fires while rotating** | Engine mutex & state check | Second rotation rejected with `InvalidStateTransition` | `RotatingSegment` (unaffected) |
| **Stop called before rotation** | Engine mutex | Timer cancelled immediately | `Stopping` $\rightarrow$ `Idle` |
| **Stop called during rotation** | Inside `stopRecording()` | Marks state `Stopping`, allows outgoing file to finalize, aborts next segment | `Idle` with finalized outgoing segment |
| **Next staging file creation fails** | `OutputFileManager` | Aborts rotation, isolates outgoing segment, shuts down pipeline | `RecordingState.Error(StorageUnavailable)` |
| **Outgoing finalization fails / 0-byte** | Validation step | Outgoing renamed to `.corrupted.mp4`, next segment aborted | `RecordingState.Error(SegmentFinalizationFailed)` |
| **Hardware encoder crashes during rotation** | `startCapture()` | Quarantines staging file, releases camera resources | `RecordingState.Error(EncoderInitializationFailed)` |
| **Stale callback arrives from prior segment** | Generation token check | `sessionId` or sequence mismatch detected; event discarded | No state corruption |

---

## 6. Integration Contract (`RecordingEngine`)

```kotlin
interface RecordingEngine {
    val state: StateFlow<RecordingState>
    val activeSession: RecordingSession?
    val activeSegment: VideoSegment?
    val lastFinalizedSegment: VideoSegment?
    val finalizedSegments: SharedFlow<VideoSegment>

    suspend fun startRecording(trigger: RecordingTrigger, config: RecordingConfiguration): AppResult<RecordingSession>
    suspend fun rotateSegment(): AppResult<VideoSegment>
    suspend fun stopRecording(reason: StopReason): AppResult<VideoSegment?>
    suspend fun acknowledgeError(): AppResult<Unit>
    fun release()
}
```
