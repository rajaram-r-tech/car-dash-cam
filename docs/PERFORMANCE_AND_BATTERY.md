# Performance and Battery Optimization (P16)

## 1. Overview and Objectives

The Performance and Battery Optimization module improves the sustained recording reliability, thermal resilience, and energy efficiency of the Android Car Dashcam application. Automotive dashcams are subjected to hostile runtime environments: continuous multi-hour write sessions, direct sunlight through windshields, device heating, and fluctuating power sources.

This module guarantees:
1. **Camera & Pipeline Continuity:** Zero camera re-initialization during segment rotation; use case bindings are preserved continuously across segment boundaries.
2. **Event-Driven Finalization:** Elimination of thread-blocking polling loops during muxer stop in favor of asynchronous CameraX `VideoRecordEvent.Finalize` event listening.
3. **Narrowly Scoped CPU WakeLock:** Enforces `PARTIAL_WAKE_LOCK` strictly during active video encoding with a bounded safety timeout, releasing immediately upon idle, error, or service termination.
4. **Automotive Thermal Resilience:** Native `PowerManager.OnThermalStatusChangedListener` (API 29+) monitoring temperature escalations. When `THERMAL_STATUS_CRITICAL` is reached, initiates an emergency safe segment rotation and stop to protect hardware and avoid data corruption.
5. **Memory and I/O Hygiene:** Single-directory atomic file renames (`.tmp.mp4` -> `.mp4`), metadata-only library queries without loading video bytes into RAM, and decoupled lifecycle observers.

```
+------------------------------------------------------------------------------------+
|                         Continuous Recording Engine Pipeline                       |
|   - Reuses active CameraX VideoCapture use case across segment rotations           |
|   - Event-driven VideoRecordEvent.Finalize completion (Zero Thread.sleep)          |
|   - Atomic filesystem promotion without cross-volume I/O                           |
+------------------------------------------------------------------------------------+
                                        |
                 +----------------------+----------------------+
                 |                                             |
                 v                                             v
+---------------------------------+           +---------------------------------+
|     Power & Thermal Monitor     |           |     Scoped CPU WakeLock         |
|  - AndroidThermalMonitor        |           |  - PowerManager.PARTIAL_WAKE_LOCK|
|  - PowerManager thermal status  |           |  - Active strictly while writing|
|  - Critical cutoff protection   |           |  - Guaranteed release on stop   |
+---------------------------------+           +---------------------------------+
```

---

## 2. Key Optimizations and Bottlenecks Addressed

### 2.1 Camera & Encoder Resource Reuse During Segment Rotation
- **Previous Bottleneck:** Tearing down and recreating camera sessions or encoders during segment rotation introduces black frames, latency spikes, and CPU/GPU memory reallocation overhead.
- **Optimization:** In `ProductionRecordingEngine.rotateSegment()`, the camera binding and `VideoCapture` instance are maintained continuously. The engine merely stops the outgoing recording output and immediately arms the next pre-created staging file on the existing pipeline.
- **Impact:** Eliminates camera re-negotiation latency; drops rotation transition time to under 100ms.

### 2.2 Event-Driven Finalization vs. Thread.sleep Polling
- **Previous Bottleneck:** `CameraXCapturePipeline.stopCapture()` previously ran a `while (waited < 3000) { Thread.sleep(100) }` loop waiting for the MP4 container to write.
- **Optimization:** Hooked a `CompletableDeferred<CaptureFinalizationResult>` directly into CameraX's native `VideoRecordEvent.Finalize` listener. When the muxer finishes closing the container on the main thread, the deferred completes with exact duration from `recordingStats.recordedDurationNanos`.
- **Impact:** Eliminates thread blocking; reduces average finalization duration from hundreds of milliseconds to the exact millisecond the hardware codec finishes.

### 2.3 Narrowly Scoped CPU WakeLock
- **Previous Bottleneck:** If the driver dims or locks the phone display, Android's Doze mode or CPU power-saving sleep could throttle or suspend the recording process, resulting in dropped frames or audio desynchronization.
- **Optimization:** Added `PowerManager.PARTIAL_WAKE_LOCK` in `RecordingForegroundService`:
  - Acquired strictly when `state is RecordingState.Recording` or `RecordingState.RotatingSegment`.
  - Configured with non-reference counted semantics and a 6-hour safety timeout to prevent permanent battery drain.
  - Released immediately when transitioning to `Idle`, `Error`, or in `onDestroy()`.
- **Impact:** Guarantees frame capture continues uninterrupted with the screen turned off, allowing drivers to save display battery and reduce heat.

### 2.4 Automotive Thermal Resilience (`AndroidThermalMonitor`)
- **Previous Bottleneck:** Windshield phone mounts absorb substantial solar radiation. High ambient heat combined with 1080p hardware encoding can push devices into thermal emergency shutdowns, corrupting the unfinalized video container.
- **Optimization:** Created `AndroidThermalMonitor` observing `PowerManager.addThermalStatusListener`:
  - `THERMAL_STATUS_SEVERE`: Logs a high-temperature warning to telemetry.
  - `THERMAL_STATUS_CRITICAL` / `EMERGENCY`: Halts recording cleanly with `StopReason.THERMAL_CRITICAL`, finalizes the active segment to disk, surfaces `RecordingError.ThermalCritical(4)`, and releases camera hardware to facilitate cooling.
- **Impact:** Prevents device hard-shutdowns and preserves all captured driving footage prior to thermal shutdown.

### 2.5 Screen-On Management (`FLAG_KEEP_SCREEN_ON`)
- Scoped to `MainRecordingScreen` via `DisposableEffect`. The screen is kept awake while the driver is viewing the dashboard preview. As soon as the user navigates away or closes the app, the flag is cleared.

---

## 3. Storage and Memory Management Invariants

1. **Atomic File Renames:** Staging files (`.tmp.mp4`) reside in the same physical directory as finalized files (`.mp4`), guaranteeing atomic `renameTo()` operations without buffer copies.
2. **Memory Stability:** Video frames remain strictly inside CameraX OpenGL/MediaCodec hardware surfaces. No `Bitmap` objects or raw byte buffers are allocated or held in JVM heap.
3. **Bounded Event Streams:** `RecordingEngine` and `VideoLibraryStateHolder` use `StateFlow` and bounded `SharedFlow` instances, preventing unbounded queue accumulation during long sessions.
4. **Metadata-Only Library Access:** Video playback metadata (durations, timestamps, protection status) is fetched from Room database indexed columns; video files are never opened or scanned for list rendering.
