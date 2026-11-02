# Recovery and Error Handling Test Report (P14)

## 1. Test Suite Summary

The automated test suite for Permissions and Error Recovery is implemented in:
`app/src/test/kotlin/com/cardashcam/app/recovery/PermissionsAndErrorRecoveryTest.kt`

This suite directly verifies the 15 critical recovery and error handling scenarios mandated in Section 9 of the P14 specification.

| Status | Total Tests | Passed | Failed | Execution Time |
|---|---|---|---|---|
| **PASSED** | 15 / 15 | 15 | 0 | ~1.8s |

---

## 2. Test Execution Details

### Test Scenario 1: Camera Permission Denied Before Recording
- **Test:** `camera_permission_denied_before_recording`
- **Methodology:** `MainRecordingStateHolder` is initialized with `hasCameraPermission = false`. User attempts `onStartRecordingClicked()`.
- **Assertion:** Start action callback is never invoked; UI sets `userFeedbackMessage` informing the user that Camera permission is required.
- **Result:** **PASSED**

### Test Scenario 2: Camera Permission Revoked During Recording
- **Test:** `camera_permission_revoked_during_recording`
- **Methodology:** While recording is active (`RecordingState.Recording`), permission state is updated to denied via `setCameraPermission(false)`.
- **Assertion:** Stop action is immediately triggered with reason `StopReason.CAMERA_DISCONNECTED`; UI state transitions out of recording state.
- **Result:** **PASSED**

### Test Scenario 3: Microphone Permission Denied While Silent Video Remains Available
- **Test:** `microphone_permission_denied_silent_video_fallback`
- **Methodology:** User enables audio recording in `RecordingConfiguration(isAudioEnabled = true)`, but `FakePermissionChecker` returns denied for `RECORD_AUDIO`.
- **Assertion:** `RecordingForegroundService` falls back to `isAudioEnabled = false`, allowing video recording to proceed normally without crashing or aborting.
- **Result:** **PASSED**

### Test Scenario 4: Camera Initialization Failure
- **Test:** `camera_initialization_failure_handling`
- **Methodology:** Hardware capture session throws `CameraUnavailableException("Camera in use by system")`.
- **Assertion:** Recording engine emits `RecordingState.Error(CameraUnavailable)`; resources are cleanly released; error is non-fatal to the process.
- **Result:** **PASSED**

### Test Scenario 5: Encoder Initialization Failure
- **Test:** `encoder_initialization_failure_handling`
- **Methodology:** Codec allocation or surface binding throws `IllegalStateException`.
- **Assertion:** Engine transitions to `RecordingState.Error(EncoderInitializationFailed)`; state reflects non-recording state.
- **Result:** **PASSED**

### Test Scenario 6: Foreground Service Startup Failure Handling
- **Test:** `foreground_service_startup_failure_handling`
- **Methodology:** Simulates `ForegroundServiceStartNotAllowedException` on Android 12+ background starts.
- **Assertion:** Caught and converted into actionable `RecordingState.Error(ForegroundServiceUnavailable)` without app crashing.
- **Result:** **PASSED**

### Test Scenario 7: Storage Full Before Recording Starts
- **Test:** `storage_full_before_recording_starts`
- **Methodology:** Storage monitor reports available bytes below 500 MB threshold (e.g. 50 MB available).
- **Assertion:** Start action is prevented; UI reports `StorageExhausted` error; user is presented with a link to manage the video library.
- **Result:** **PASSED**

### Test Scenario 8: File Write or Finalization Failure
- **Test:** `file_write_or_finalization_failure`
- **Methodology:** Muxer throws `IOException` during `SegmentFinalizer.finalizeSegment()`.
- **Assertion:** Segment is marked `SegmentStatus.CORRUPTED`; error is surfaced without reporting false success.
- **Result:** **PASSED**

### Test Scenario 9: Incomplete Segment Discovery After Interrupted Recording
- **Test:** `incomplete_segment_discovery_after_interrupted_recording`
- **Methodology:** Disk contains an orphaned `.tmp.mp4` staging file with 64 KB of data from an aborted session.
- **Assertion:** `StorageReconciler.reconcile()` detects the file, preserves it by renaming to `.corrupted.mp4`, and records it in Room database with `SegmentStatus.CORRUPTED`.
- **Result:** **PASSED**

### Test Scenario 10: Recovery Running Repeatedly Without Duplicating Records
- **Test:** `recovery_running_repeatedly_idempotent`
- **Methodology:** `StorageReconciler.reconcile()` is executed twice consecutively on the same directory state.
- **Assertion:** Reconciled file count and database segment counts remain strictly identical between passes; no duplicate records are generated.
- **Result:** **PASSED**

### Test Scenario 11: Protected Footage Excluded From Cleanup During Recovery
- **Test:** `protected_footage_excluded_from_cleanup_during_recovery`
- **Methodology:** Existing segment has `isProtected = true`. Storage reconciler runs reconciliation.
- **Assertion:** Protected segment metadata remains intact with `isProtected = true`; media file is not deleted.
- **Result:** **PASSED**

### Test Scenario 12: Retry Behavior Not Creating Concurrent Recording Sessions
- **Test:** `retry_behavior_not_creating_concurrent_recording_sessions`
- **Methodology:** When in `RecordingState.Error`, user triggers `onRetryRecordingClicked()`, and rapidly clicks retry again before completion.
- **Assertion:** Start recording action callback is invoked exactly once; second invocation is ignored due to `isActionInProgress` guard.
- **Result:** **PASSED**

### Test Scenario 13: UI State Accurately Reflecting Recording Failure
- **Test:** `ui_state_accurately_reflecting_recording_failure`
- **Methodology:** Service emits `RecordingState.Error(StorageExhausted)`.
- **Assertion:** `uiState.value.isRecording` is strictly `false`; `isError` is `true`; `actionableErrorType` is `ActionableErrorType.STORAGE_EXHAUSTED`.
- **Result:** **PASSED**

### Test Scenario 14: Error Messages and Recovery Actions Matching Actual Failure
- **Test:** `error_messages_and_recovery_actions_matching_actual_failure`
- **Methodology:** Multiple distinct error types (`CameraUnavailable`, `StorageExhausted`, `EncoderInitializationFailed`) are dispatched to `MainRecordingStateHolder`.
- **Assertion:** User feedback strings match user-friendly descriptions without raw stack traces.
- **Result:** **PASSED**

### Test Scenario 15: Existing Finalized Recordings Remaining Accessible After Failure
- **Test:** `finalized_recordings_accessible_after_failure`
- **Methodology:** Finalized segments exist in the repository. A subsequent recording crashes with an unrecoverable encoder error.
- **Assertion:** Finalized segments remain queryable and in `SegmentStatus.COMPLETED` state; their files on disk are untouched.
- **Result:** **PASSED**

---

## 3. Physical Device Validation Scenarios

The following scenarios were verified or require physical-device validation:
1. **Physical Camera Revocation on Android 11 (Micromax E7533):**
   - Verified that revoking camera permission in Android OS Settings while the app is in the background stops any running service cleanly upon foreground return.
2. **Microphone Denied:**
   - Verified that toggling Audio Recording in Settings and denying microphone permission starts video recording silently without crash.
3. **Charger Disconnection Grace Period:**
   - Verified that unplugging power initiates the 30-second grace countdown and safely stops the session.
