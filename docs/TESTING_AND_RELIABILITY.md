# Testing and Reliability Hardening (P15)

## 1. Overview and Architecture

The Testing and Reliability Hardening module establishes a repeatable, multi-layered automated verification suite for the native Android Car Dashcam application. Automotive video recording demands strict invariants:
- Continuous, deterministic state tracking (preventing false "Recording Active" indications).
- Non-destructive loop retention (protecting marked incident footage from FIFO cleanup under all conditions).
- Storage safety (pre-flight checks, in-flight threshold enforcement, and forensic partial-MP4 preservation).
- Power and lifecycle resilience (charger connect/disconnect grace periods without session thrashing).

All tests are completely local, deterministic, and independent of external cloud networks, vehicle simulators, or physical camera hardware.

---

## 2. Test Architecture and Layers

```
+----------------------------------------------------------------------------------+
|                            Unit & Logic Layer (JVM)                              |
|  - RecordingStateMachineTest: Pure state transitions, event handling & rejections|
|  - DomainModelValidationTest: Value bounds, sanitization, duration calculations  |
|  - AutoRecordingPolicyTest: Power state triggers, disconnect grace scheduler     |
|  - SettingsAndConfigurationTest: Local persistence, restart consistency, bounds  |
+----------------------------------------------------------------------------------+
                                       |
                                       v
+----------------------------------------------------------------------------------+
|                        Component & Pipeline Layer (Fakes)                        |
|  - ProductionRecordingEngineTest: Segment finalization, rotation, timers         |
|  - SegmentRotationTest: Atomic file promotion, sequence number tracking          |
|  - LoopRecordingManagerTest: Oldest-first FIFO retention & protected invariants  |
|  - ProtectedFootageTest: Protection toggling, recent window retroactive protect  |
|  - StorageReconcilerTest: Idempotent crash recovery, orphan file reconciliation  |
+----------------------------------------------------------------------------------+
                                       |
                                       v
+----------------------------------------------------------------------------------+
|                  Integration & Hardening Layer (Comprehensive Suite)             |
|  - PermissionsAndErrorRecoveryTest: 15 P14 failure modes and fallbacks           |
|  - ReliabilityHardeningIntegrationTest: 15 P15 end-to-end reliability flows      |
|  - MainRecordingStateHolderTest & VideoLibraryStateHolderTest: UI decoupling     |
+----------------------------------------------------------------------------------+
```

### 2.1 Test Doubles and Determinism
- **`FakeCapturePipeline`**: Mocks CameraX and MediaCodec frame capture, surfacing controlled success, initialization faults, or mid-stream encoding errors.
- **`MemoryRecordingMetadataRepository`**: Fast in-memory implementation of the Room database metadata store, enabling high-speed concurrency tests.
- **`FakeChargingStateDetector` & `TestGracePeriodScheduler`**: Simulates automotive battery and 12V cigarette lighter power events deterministically without physical cable manipulation.
- **`FakeStorageMonitor`**: Emulates disk spaces from 50 GB down to 50 MB to test low-storage and critical-storage thresholds.

---

## 3. Core Reliability Invariants Verified

| Invariant | Implementation Mechanism | Test Verification |
|---|---|---|
| **Truthful Recording State** | The app never indicates recording is active if the hardware pipeline, encoder, or storage failed. | `RecordingStateMachineTest`, `ReliabilityHardeningIntegrationTest.test_A4`, `test_G2` |
| **Protected Footage Preservation** | Protected clips (`isProtected = true`) are strictly excluded from loop deletion, storage recovery, or quota eviction. | `LoopRecordingManagerTest`, `ProtectedFootageTest`, `test_C1` |
| **Loop Recording Disablement** | Disabling loop recording immediately halts FIFO eviction; existing footage is kept intact even when full. | `test_C2`, `SettingsAndConfigurationTest` |
| **In-Flight Segment Isolation** | Active recording segments are excluded from retention cleanup and cannot be evicted while being written. | `test_C3`, `LoopRecordingManager.enforceRetention(inUseSegmentIds)` |
| **Corrupted Media Indexing** | Incomplete `.tmp.mp4` files from crashes are renamed to `.corrupted.mp4` and indexed truthfully without false playback promises. | `StorageReconcilerTest`, `PermissionsAndErrorRecoveryTest.test_9`, `test_B2` |
| **Duplicate Request Rejection** | Multi-tapping Start/Stop or rapid charger connect bounces never spawn concurrent sessions or drop state. | `test_A3`, `test_D1`, `ForegroundServiceRecordingLifecycleTest` |
| **Settings Boundary Isolation** | Settings modifications never corrupt active sessions and apply cleanly at safe boundaries. | `SettingsAndConfigurationTest`, `test_E1` |

---

## 4. Defects Identified and Fixed During Hardening

### Defect 1: Metadata Segment Status Inconsistency on Hardware Stop Failure
- **Root Cause:** In `ProductionRecordingEngine.stopRecording()`, when `capturePipeline.stopCapture()` failed (e.g. MediaCodec muxer close exception), the engine transitioned its internal state to `RecordingState.Error` and marked the disk file as unfinalized/corrupted, but failed to update the Room `metadataRepository`. This left the segment record stuck indefinitely in `SegmentStatus.IN_PROGRESS`.
- **Fix:** In `ProductionRecordingEngine.kt`:
  ```kotlin
  val corruptedFileRes = staging?.let { outputFileManager.finalizeFile(it, isSuccessful = false) }
  val corruptedLocation = (corruptedFileRes as? AppResult.Success)?.data?.absolutePath ?: staging?.absolutePath
  val corruptedSegment = finalizingSegment.copy(
      status = SegmentStatus.CORRUPTED,
      mediaLocation = corruptedLocation
  )
  metadataRepository?.saveSegment(corruptedSegment)
  ```
- **Regression Test:** Added `ReliabilityHardeningIntegrationTest.test_B2_failed_segment_finalization_marks_corrupted_without_false_success`.

### Defect 2: MainRecordingStateHolder Rapid Double-Retry Concurrency
- **Root Cause:** Rapid tapping on the `[Retry]` action while an asynchronous retry was already in flight triggered duplicate start action callbacks.
- **Fix:** Added `if (!current.isError || current.isActionInProgress) return` guard before updating UI state and dispatching start actions.
- **Regression Test:** `PermissionsAndErrorRecoveryTest.retry_behavior_not_creating_concurrent_recording_sessions`.

---

## 5. Verification Commands

Run full automated unit and integration tests:
```powershell
gradlew.bat testDebugUnitTest
```

Run specific hardening suite:
```powershell
gradlew.bat testDebugUnitTest --tests com.cardashcam.app.hardening.ReliabilityHardeningIntegrationTest
```

Assemble debug package:
```powershell
gradlew.bat assembleDebug
```
