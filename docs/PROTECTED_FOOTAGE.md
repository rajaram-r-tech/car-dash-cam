# Protected Footage and Incident Handling (P12)

## 1. Overview and Architecture

The Protected Footage and Incident Handling subsystem allows users to safeguard critical dashcam recordings from automatic FIFO loop-recording eviction. Protection state is persisted locally in the Room SQLite database, ensuring it survives process termination, app updates, and device reboots.

All operations operate 100% locally and offline without external accounts, cloud storage, analytics, or remote network dependencies.

```
       +---------------------------------------------+
       | UI: MainRecordingScreen / VideoLibraryScreen|
       +---------------------------------------------+
               |                             |
     [Protect Recent]              [Toggle Protection]
               |                             |
               v                             v
       +---------------------------------------------+
       |   ProductionRecordingStorageRepository     |
       +---------------------------------------------+
          |                         |
          | (Active Tag)            | (Room Persistence)
          v                         v
+------------------------+   +---------------------------------------+
| ProductionRecording-  |   | RoomRecordingMetadataRepository /     |
| Engine                 |   | VideoSegmentDao                       |
| (activeSegmentProtected|   | UPDATE video_segments SET isProtected |
+------------------------+   +---------------------------------------+
                                    |
                                    v
                     +-------------------------------+
                     |      LoopRecordingManager     |
                     | - Filters out protected clips |
                     | - Pre-deletion live verify    |
                     +-------------------------------+
```

---

## 2. Protection Behavior and Persistence (FR-01, FR-02)

### 2.1 Persistence Mechanics
- Protection state is backed by the `isProtected` boolean column in the Room `video_segments` table.
- Room DAO provides atomic updates:
  ```kotlin
  @Query("UPDATE video_segments SET isProtected = :isProtected WHERE id = :segmentId")
  suspend fun updateProtection(segmentId: String, isProtected: Boolean)
  ```
- Updates are idempotent and transactional. Repeated requests to protect an already-protected segment (or unprotect an unprotected segment) execute smoothly without crashing or corrupting state.
- Protection changes take effect immediately across all screens via Kotlin `StateFlow` reactive streams.

### 2.2 Unprotection (FR-02)
- Users can unprotect footage at any time from the Video Library or details view.
- When unprotected, the segment becomes eligible for normal FIFO loop-recording cleanup according to the configured storage retention policy.
- Unprotecting a segment does **not** trigger immediate deletion unless the loop recording retention policy is triggered by storage pressure during recording or explicit maintenance.

---

## 3. Loop-Recording Integration (FR-04)

### 3.1 FIFO Eviction Invariants
1. **Strict Exclusion:** Protected segments (`isProtected == true`) are filtered out at query time (`getOldestEligibleSegments`) and never evaluated as deletion candidates.
2. **Concurrent Protection Safety:** Immediately prior to deleting a file on disk (`File.delete()`), `LoopRecordingManager` queries a fresh snapshot of the segment from `RecordingMetadataRepository`. If the segment was protected in the brief window between candidate selection and file deletion, eviction is aborted immediately.
3. **Storage Pressure Handling:** If disk space is exhausted and all existing recordings are protected, `LoopRecordingManager` returns `AppResult.Failure(AppError.StorageFull)`. It will **never** silently delete protected footage to make space.

---

## 4. Protect Recent Footage (FR-03)

### 4.1 Lookback Window Mechanics
Users can tap **Protect Recent** from the top bar in the Video Library or the **PROTECT** HUD button during recording.
- Lookback duration defaults to **10 minutes** (`DEFAULT_LOOKBACK_DURATION_MS = 600_000L`).
- Segments whose end time (or start time) falls within `[currentTime - lookbackDuration, currentTime]` have their `isProtected` flag persisted to `true`.
- The number of protected segments is reported back to the user via UI snackbar/banner.
- Gracefully handles empty libraries by indicating zero clips were affected.

### 4.2 Active In-Progress Recording Tagging (FR-06)
- When **Protect Recent** is triggered while active recording is in progress, the action invokes `ProductionRecordingEngine.protectActiveSegment()`.
- The engine marks an atomic volatile flag `@Volatile private var activeSegmentProtected = true`.
- During active writing, the video file is untouched (not renamed, moved, or closed prematurely), preventing pipeline corruption.
- When the active segment is finalized (on rotation or recording stop), `activeSegmentProtected` is read, ensuring the finalized `VideoSegment` entity is committed to Room with `isProtected = true`.
- The flag then automatically resets for the subsequent segment unless re-triggered.

---

## 5. Explicit Manual Deletion (FR-07)

- Automatic loop cleanup and manual user deletion are strictly separated.
- Manual deletion allows users to intentionally remove protected clips, but enforces a safety guardrail:
  - If a user attempts to delete a protected clip, standard deletion is blocked and an explicit **Delete Protected Footage** confirmation dialog is presented:
    > "This recording is currently protected. Deleting it will permanently remove the video file and its metadata. Are you sure you want to proceed?"
  - Confirming this dialog passes `allowProtected = true` to `RecordingStorageRepository.deleteSegment`.
  - The underlying file is deleted first; if disk deletion fails, the database metadata is preserved to avoid orphan files on disk.

---

## 6. Library and HUD Integration (FR-05)

1. **Cockpit HUD (`MainRecordingScreen.kt`):**
   - High-visibility amber button `🛡 PROTECT` allows instant single-tap incident marking while driving.
   - Triggers `protectRecentFootage` on the repository, protecting lookback history and active recording.
2. **Library Screen (`VideoLibraryScreen.kt`):**
   - `🛡 Protect Recent` action in top app bar.
   - Filter chips: `All` vs `Protected` for instant access to flagged clips.
   - Recording cards display a prominent gold `PROTECTED` badge with a lock icon.
   - Quick action icon to toggle protection directly on each card without opening the player.

---

## 7. Known Limitations and Non-Goals
- **No Accelerometer Crash Detection:** Manual trigger only. Automatic crash detection via sensors or machine learning models was intentionally excluded per prompt constraints.
- **Single Volume Retention:** Storage quotas operate on the primary video directory configured in `OutputFileManager`.
- **Zero Cloud / Account:** Fully offline, local storage only.
