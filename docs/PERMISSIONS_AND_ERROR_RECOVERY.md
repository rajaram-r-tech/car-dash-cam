# Permissions and Error Recovery (P14)

## 1. Overview and Architecture

The Permissions and Error Recovery module establishes a fault-tolerant, resilient foundation for the native Android Car Dashcam application. Video recording in moving vehicles involves unpredictable physical and platform conditions: sudden power cuts, operating system resource preemption, storage exhaustion, camera hardware conflicts, and runtime permission revocations.

This module guarantees:
1. **Accurate State Truth:** The application never displays an active recording state when recording has failed or stalled.
2. **Permission Transparency:** Clear rationale and routing for runtime permissions (Camera, Microphone, Notifications) without loops or blocking silent recording when audio is denied.
3. **Storage Resilience & Reconciliation:** Deterministic reconciliation on startup identifying active, completed, and orphaned temporary files. Partial recordings with valid data are preserved as `.corrupted.mp4` for post-incident recovery rather than silently deleted or falsely promised as playable.
4. **Data Protection Invariants:** Protected clips and verified finalized recordings are strictly isolated from automatic recovery or quota cleanups.
5. **No Infinite Loops or Silent Failures:** Controlled, bounded retries with user-actionable error states (Retry, Open Settings, Free Storage, Dismiss).

```
+--------------------------------------------------------------------------------+
|                             MainRecordingScreen (UI)                           |
|   - Real-time HUD with truthful state feedback (Recording, Idle, Error)        |
|   - Permission Rationale dialogs & Settings link                               |
|   - Actionable Recovery Cards: [Retry] [Open Settings] [Manage Library]        |
+--------------------------------------------------------------------------------+
                                       |
                                       v
+--------------------------------------------------------------------------------+
|                        RecordingForegroundService (Lifecycle)                  |
|   - Pre-flight storage checks (500 MB minimum threshold)                       |
|   - Automatic background reconciliation on startup (`StorageReconciler`)       |
|   - Active recording health monitor (Storage & Permission revocation checks)   |
|   - Graceful camera and encoder teardown on error                              |
+--------------------------------------------------------------------------------+
             |                                                  |
             v                                                  v
+---------------------------------------+      +---------------------------------+
|        AndroidPermissionChecker       |      |        StorageReconciler        |
|  - CAMERA (Mandatory)                 |      |  - Scans orphan `.tmp.mp4`      |
|  - RECORD_AUDIO (Optional fallback)   |      |  - Preserves >0B to `.corrupted`|
|  - POST_NOTIFICATIONS (API 33+)       |      |  - Reconciles DB with disk      |
|  - Settings Intent router             |      |  - Excludes protected segments  |
+---------------------------------------+      +---------------------------------+
```

---

## 2. Permission Model and Lifecycle Handling

### 2.1 Camera (`android.permission.CAMERA`)
- **Requirement:** Mandatory for video recording.
- **Request Flow:** Requested when the user navigates to the dashcam recording screen or initiates recording.
- **Rationale:** Explains to the user that camera access is required to capture continuous road video for safety and incident documentation.
- **Denial & Revocation:**
  - If denied normally, displays actionable explanation and a "Grant Permission" button.
  - If permanently denied ("Don't ask again") or revoked while the app is in the background, redirects the user to Android App Info settings via `Settings.ACTION_APPLICATION_DETAILS_SETTINGS`.
  - When revoked during active recording, the background health monitor terminates recording immediately with `RecordingError.CameraDisconnected` and releases all camera resources.

### 2.2 Microphone (`android.permission.RECORD_AUDIO`)
- **Requirement:** Optional. Audio recording is disabled by default in settings.
- **Graceful Fallback:** If the user enables audio capture in settings but denies microphone permission, the app **does not abort or block video recording**. Instead, it automatically falls back to silent video capture and displays a non-blocking toast/notice: *"Microphone permission denied. Continuing in silent video mode."*
- **Privacy Assurance:** Microphone access is never requested or captured unless explicitly enabled in settings.

### 2.3 Notifications (`android.permission.POST_NOTIFICATIONS`)
- **Platform Scope:** Android 13+ (API 33+). On API 32 and below, notification permission is granted at installation.
- **Purpose:** Required to present the continuous foreground service notification informing the user that recording is active in the background.
- **Non-blocking Behavior:** If the user denies notification permissions, the foreground service can still operate as a foreground service under Android platform rules, but notifications will not be visually posted. The app informs the user that system notification status will be muted.

---

## 3. Failure Modes and Recovery Strategies

| Failure Mode | Trigger / Detection | System Response | Recovery / User Action |
|---|---|---|---|
| **Camera In Use / Unavailable** | `CameraUnavailableException` or hardware preemption by another app | Recording transitions to `RecordingState.Error(CameraUnavailable)`. | Actionable card: *"Camera is unavailable; close other camera apps and retry."* with `[Retry]` button. |
| **Camera Disconnected / Sensor Crash** | Camera device error callback or physical USB/sensor disconnect | Active session halted; partial segment closed if possible; state set to `Error(CameraDisconnected)`. | Prompts user to check camera connection and re-enter screen. |
| **Encoder Initialization Failed** | Surface configuration failure, unsupported profile, or codec crash | Camera session closed; pipeline released; state set to `Error(EncoderInitializationFailed)`. | State resets cleanly; user can retry or adjust resolution in Settings. |
| **Storage Exhausted Before Recording** | Pre-flight free space < 500 MB threshold | Service refuses to start recording; transitions to `Error(StorageExhausted)`. | UI prompts *"Low storage space (<500 MB). Delete old clips or insert SD card."* with `[Manage Library]` button. |
| **Storage Exhausted During Recording** | Periodic free space check detects space < 500 MB or write failure | Immediate emergency rotation/closure of current segment; halts recording; updates state to `Error(StorageExhausted)`. | Prevents filesystem corruption; prompts user to free storage. |
| **Permission Revoked While Recording** | App process resumed or active health monitor detects revoked `CAMERA` permission | Engine halts recording; releases camera; transitions to `Error(CameraDisconnected)`. | UI prompts to re-grant permission in system settings. |
| **Process Crash / Sudden Power Loss** | Device shutdown or OS process kill leaves incomplete `.tmp.mp4` | On next app launch / service startup, `StorageReconciler` discovers orphaned temporary files. | Non-empty temporary files renamed to `.corrupted.mp4` and tracked; 0-byte files deleted. |

---

## 4. Storage Recovery and Reconciliation Architecture

When a dashcam recording is active, it writes to a staging file format:
`temp_<sessionId>_<sequenceNumber>.tmp.mp4`

Upon clean rotation or session stop, `SegmentFinalizer` moves the file to its permanent name (`segment_<sessionId>_<timestamp>.mp4`) and records `SegmentStatus.COMPLETED` in the database.

### 4.1 Startup Reconciliation Algorithm (`StorageReconciler`)
During `RecordingForegroundService.onCreate()` or app startup, `StorageReconciler.reconcile()` performs an idempotent two-phase reconciliation:

1. **Phase 1: Orphaned File Detection**
   - Scans the storage directory for any `*.tmp.mp4` files.
   - For each temporary file:
     - If `file.length() == 0L`: Deleted as an empty aborted recording artifact.
     - If `file.length() > 0L`: Renamed to `<original_name>.corrupted.mp4`. A segment record with `SegmentStatus.CORRUPTED` is persisted in the database so the partial footage is accounted for and accessible for forensic retrieval.
2. **Phase 2: Metadata and Filesystem Synchronization**
   - Iterates through all recorded segments in the Room database:
     - If marked `PENDING` or `ACTIVE`, checks whether the media file exists. If missing or incomplete, updates status to `CORRUPTED`.
     - If marked `COMPLETED` but the media file is missing from disk, marks status as `CORRUPTED` (missing media).
3. **Protection Invariants:**
   - Any segment with `isProtected = true` is strictly excluded from cleanup or status downgrades.

### 4.2 Limitations of Partial MP4 Recovery
Standard MP4 containers store the indexing metadata (`moov` atom) at the end of the file during muxer finalization. If an application crashes or power is cut before `MediaMuxer.stop()` writes the `moov` atom:
- The video frames (`mdat` payload) are physically present on disk, but the container lacks sample tables and timescale indices.
- **Truthful UX Guarantee:** The application **never** renames an unfinalized `.tmp.mp4` to `.mp4` and presents it as a playable segment. Doing so would cause media players and ExoPlayer to crash.
- Instead, files are safely cataloged as `.corrupted.mp4`, preserving the data on disk without breaking user expectations or playback pipelines.

---

## 5. Bounded Retry and Concurrency Controls

To avoid infinite loops and battery/resource drain:
1. **No Automatic Infinite Retries:** The system does not loop continuously trying to reopen a failing camera.
2. **Explicit User-Initiated Retry:** Retries must be initiated via the UI `[Retry]` action.
3. **Idempotent Retry Guard:** `MainRecordingStateHolder.onRetryRecordingClicked()` enforces:
   ```kotlin
   if (!current.isError || current.isActionInProgress) return
   ```
   This prevents race conditions from rapid multi-tapping, ensuring only one recording start action can be queued or dispatched at a time.
