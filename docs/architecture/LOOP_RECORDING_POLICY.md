# Loop Recording & Retention Policy (P07)

## 1. Overview & Storage Quota Model

The Android Mobile Dash Camera application bounds its storage footprint through automated loop recording, deleting the oldest eligible segments as disk space or user-configured budgets are reached.

### Configurable Storage Parameters (`StorageBudgetConfig`)
- **`maxStorageBytes`**: 10 GB (Default quota reserved for managed dashcam video).
- **`minFreeSpaceBytes`**: 2 GB (Absolute system free space safety reserve).
- **`targetHeadroomBytes`**: 500 MB (Buffer freed below quota to prevent thrashing on every rotation).
- **`warningThresholdBytes`**: 3 GB (Threshold for driver alerts / low-storage notifications).

---

## 2. Retention Invariants

1. **Protected Footage Invariant**:
   - Any segment marked `isProtected = true` (or favorited) is **PERMANENTLY EXCLUDED** from automatic deletion.
   - Even if disk space drops below `minFreeSpaceBytes` and the camera is forced to halt, protected footage will never be purged.
2. **Active and Staging Exclusion**:
   - In-progress staging files (`.tmp.mp4`), finalizing segments, and active session segments are excluded from eviction candidates.
3. **Oldest-First Eviction Ordering**:
   - Segments are ordered strictly by `startTimestampUtc ASC`. The oldest completed or corrupted segments are purged first.
4. **Physical File & Metadata Synchronization**:
   - The file on disk is deleted first. Upon successful deletion (or confirmation that the file was already missing), the database record is purged.
5. **Concurrency & Idempotency**:
   - All cleanup operations are synchronized behind a coroutine `Mutex`. Multiple concurrent cleanup triggers execute sequentially without double-deletion or file contention.

---

## 3. Eviction Workflow

```mermaid
flowchart TD
    A[Storage Cleanup Triggered] --> B{Managed Bytes > Max OR Free Space < Min?}
    B -- No --> C[No Action Needed - Return Success]
    B -- Yes --> D[Query Oldest Unprotected Segments]
    D --> E[Filter: Exclude isProtected & In-Use IDs]
    E --> F{Eligible Candidates Available?}
    F -- No --> G[Fail with AppError.StorageFull - Preserve Protected]
    F -- Yes --> H[Delete Physical File on Disk]
    H --> I[Delete Room Metadata Record]
    I --> J[Recalculate Usage and Free Space]
    J --> K{Targets Satisfied: Usage <= Target & Free >= Min?}
    K -- Yes --> L[Cleanup Complete - Return Success]
    K -- No --> F
```

---

## 4. Failure Modes and Safe Halting

If all unprotected segments have been purged and storage remains below `minFreeSpaceBytes`:
- The retention engine returns `AppResult.Failure(AppError.StorageFull(...))`.
- The recording engine aborts the active session safely, flushes and finalizes the active segment, and halts in `RecordingState.Error` / `Interrupted` rather than writing until the device flash memory is completely full or crashing the OS.
