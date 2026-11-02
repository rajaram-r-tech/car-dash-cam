# Architecture Document: Offline Video Library Subsystem (P11)

## 1. Overview & Objective

The Video Library subsystem (`VideoLibraryScreen`) provides an offline-first browser for locally stored dashcam footage. It integrates directly with the existing `RecordingStorageRepository` and Room persistence layer without duplicating metadata, introducing secondary databases, or relying on external cloud/network services.

Key Capabilities:
- **Finalized Footage Discovery**: Displays validated, non-empty `.mp4` recordings retrieved from Room and validated on the physical filesystem.
- **Incomplete / Active Isolation**: Excludes files that are `IN_PROGRESS`, `FINALIZING`, or missing from disk.
- **Rich Metadata Inspection**: Renders thumbnails, recording timestamp, duration, file size, resolution, and protection status.
- **Protected Footage Preservation**: Blocks deletion of protected recordings; requires explicit unprotecting before deletion.
- **Active Recording Safety**: Rejects deletion of files currently being recorded by the foreground service.
- **Memory Conservation**: Uses an in-memory LRU cache (`AndroidThumbnailLoader`) and lazy rendering (`LazyColumn`) to avoid OOM crashes on memory-constrained devices.

---

## 2. Architecture & Data Flow

```
┌────────────────────────────────────────────────────────┐
│                  VideoLibraryScreen                    │
│   (LazyColumn, Thumbnails, Badges, Confirm Dialogs)    │
└───────────────────────────┬────────────────────────────┘
                            │ Collects uiState (StateFlow)
                            ▼
┌────────────────────────────────────────────────────────┐
│                VideoLibraryStateHolder                 │
│   - loadRecordings()                                   │
│   - requestDelete() / confirmDelete()                  │
│   - toggleProtection()                                 │
│   - selectRecordingForPlayback()                       │
└─────────────┬──────────────────────────┬───────────────┘
              │                          │
              ▼                          ▼
┌───────────────────────────┐  ┌─────────────────────────┐
│ RecordingStorageRepository│  │   ThumbnailLoader       │
│ - getRecordings()         │  │   (MediaMetadataRetriever│
│ - markProtected()         │  │    + LruCache)          │
│ - deleteSegment()         │  └─────────────────────────┘
│ - getStorageMetrics()     │
└─────────────┬─────────────┘
              ▼
┌───────────────────────────┐
│ Room DB + Local Filesystem│
│ - DashCamDatabase         │
│ - demo_recordings/        │
└───────────────────────────┘
```

---

## 3. Component Breakdown

### 3.1 UI Models and State
- **[RecordingItemUiModel](file:///c:/Users/rajar/Documents/DashCam/app/src/main/kotlin/com/cardashcam/app/ui/library/VideoLibraryUiState.kt)**: Clean immutable presentation model containing formatted timestamp, duration (`03:00`), file size (`85.5 MB`), resolution (`1080p`), protected status, and playable flags.
- **[VideoLibraryUiState](file:///c:/Users/rajar/Documents/DashCam/app/src/main/kotlin/com/cardashcam/app/ui/library/VideoLibraryUiState.kt)**: Screen state representing `isLoading`, `isRefreshing`, `recordings`, `errorMessage`, `deleteConfirmationItem`, `policyAlertMessage`, and `selectedRecordingForPlayback`.

### 3.2 State Holder & Business Rules
**[VideoLibraryStateHolder](file:///c:/Users/rajar/Documents/DashCam/app/src/main/kotlin/com/cardashcam/app/ui/library/VideoLibraryStateHolder.kt)**:
1. **Filtering Invariants**:
   - Only segments with status `COMPLETED` or `RECOVERED` are loaded.
   - Segments with status `IN_PROGRESS` or `FINALIZING` are excluded.
   - Any segment whose backing file is missing on disk (`fileChecker == false`) is filtered out from display.
2. **Metadata Enrichment**:
   - Resolution is queried from the parent `RecordingSession` and cached in memory.
   - Total managed bytes is queried from `storageRepository.getStorageMetrics()`.

---

## 4. Deletion and Protection Policies

### 4.1 Protected Recording Safety
- If a user attempts to delete a clip with `isProtected == true`:
  - The deletion confirmation dialog is **not** displayed.
  - An informational policy alert dialog is shown:
    *"Protected recording cannot be deleted directly. Please unprotect it first before deleting."*
  - The user can toggle protection status using the Lock icon (which issues `markProtected(segmentId, false)`).

### 4.2 Active Recording Safety
- Before initiating deletion, the target segment ID is verified against `activeSegmentProvider()` (supplied by `RecordingForegroundService.serviceState`).
- If the segment is currently active or being recorded:
  - Deletion is prohibited with the message: *"Cannot delete a recording that is currently active or in progress."*

### 4.3 Confirmation & Atomic Cleanup
- For eligible unprotected recordings:
  - An `AlertDialog` prompts the user with the filename.
  - Upon user confirmation, `storageRepository.deleteSegment(segmentId)` physically removes the file from disk (`File.delete()`) and removes the metadata record from Room.
  - The library list is immediately refreshed.

---

## 5. Thumbnail Loading and Memory Management

**[AndroidThumbnailLoader](file:///c:/Users/rajar/Documents/DashCam/app/src/main/kotlin/com/cardashcam/app/ui/library/ThumbnailLoader.kt)**:
- Uses Android's native `MediaMetadataRetriever` on `Dispatchers.IO`.
- Extracts a keyframe at 1.0s (`1_000_000L`).
- Downsamples bitmaps to a maximum bounding box of 320x180 px.
- Caches up to 50 bitmaps in memory using `android.util.LruCache`.
- Returns `null` on corrupted or unreadable files, triggering a clean video icon placeholder.
