# Local Storage Subsystem Architecture (P07)

## 1. Storage Location & Ownership Strategy

### 1.1 Evaluated Approaches
1. **MediaStore Shared Video Collection (`MediaStore.Video.Media` / `DCIM/CarDashCam`)**:
   - *Pros*: Directly visible in third-party gallery applications.
   - *Cons*: On Android 10+ (API 29+), writing via `ContentResolver` with `IS_PENDING = 1` incurs significant IPC overhead, risks leaving orphaned inaccessible entries on sudden power cuts/crashes, and requires user consent dialogs (`RecoverableSecurityException`) for deletion if modified or inspected by external media indexers. More crucially, exposes sensitive continuous passenger and road footage to every app with broad photo/video read permissions.
2. **App-Specific External / Dedicated Storage (`context.getExternalFilesDir(Environment.DIRECTORY_MOVIES)` or app files directory)**:
   - *Pros*: Native POSIX filesystem operations, deterministic file descriptors, fast atomic rename (`File.renameTo`), instant atomic deletions without runtime permission prompts or security dialogs, 100% privacy and isolation from third-party application snooping, and zero dangerous Android permissions (`MANAGE_EXTERNAL_STORAGE` is strictly avoided).
   - *Cons*: Clips are not automatically indexed by third-party gallery apps until explicitly exported.
3. **Selected Architectural Decision**:
   - **Primary Recording & Staging Storage**: App-specific storage directory (`files/demo_recordings` / app-specific external movies directory).
   - **Export Strategy**: For user-facing export, sharing, or long-term archiving (P13 / FR-LIB-007), the app copies the protected or selected segment to MediaStore via `ContentResolver` or shares via Android Sharesheet with temporary URI grants (`FileProvider`).

---

## 2. Metadata Schema & Database Architecture (Room)

Durable metadata persistence is implemented via Room 2.6.1 (`DashCamDatabase`) with two core entities:

### 2.1 Entity Relationship Diagram
```
┌──────────────────────────────────────────────┐
│           recording_sessions                 │
├──────────────────────────────────────────────┤
│ id (PK: UUID String)                         │
│ startTimestampUtc (Long)                     │
│ endTimestampUtc (Long?)                      │
│ trigger (MANUAL | POWER_CONNECTED)           │
│ resolution (R_1080P | R_720P)                │
│ frameRate (Int)                              │
│ segmentDurationMinutes (Int)                 │
│ segmentDurationSeconds (Int)                 │
│ isAudioEnabled (Boolean)                     │
│ includeTimestamp (Boolean)                   │
│ includeSpeed (Boolean)                       │
│ speedUnit (KMH | MPH)                        │
│ includeCompass (Boolean)                     │
│ segmentCount (Int)                           │
│ failureReason (String?)                      │
└──────────────────────┬───────────────────────┘
                       │ 1:N
┌──────────────────────▼───────────────────────┐
│             video_segments                   │
├──────────────────────────────────────────────┤
│ id (PK: UUID String)                         │
│ sessionId (FK: String, Indexed)              │
│ sequenceNumber (Int)                         │
│ startTimestampUtc (Long, Indexed)            │
│ endTimestampUtc (Long?)                      │
│ mediaLocation (String? Canonical path)       │
│ status (IN_PROGRESS | FINALIZING |           │
│         COMPLETED | CORRUPTED | RECOVERED)   │
│ fileSizeBytes (Long)                         │
│ durationMs (Long)                            │
│ isProtected (Boolean, Compound Index)        │
└──────────────────────────────────────────────┘
```

### 2.2 Segment Status Lifecycle
```
[Start Recording] ──> IN_PROGRESS (.tmp.mp4 created)
                             │
                      [Rotation Trigger]
                             │
                             ▼
                         FINALIZING (Muxer flushing moov atom)
                             │
         ┌───────────────────┴───────────────────┐
         │                                       │
    (Size > 0 & OK)                     (0-byte / Muxer Error)
         │                                       │
         ▼                                       ▼
     COMPLETED (.mp4)                        CORRUPTED (.corrupted.mp4)
         ▲
         │ (Startup Recovery)
     RECOVERED (Unindexed valid .mp4 discovered on disk)
```

---

## 3. Storage Allocation and Staging Invariants

- **Unique Output Allocation**: Staging files follow the strict pattern `DASHCAM_<YYYYMMDD_HHMMSS>_seq<N>_<uuid>.tmp.mp4`.
- **Pre-allocation Capacity Check**: Before allocating staging destinations, available storage space is verified against `minFreeSpaceBytes`. If below threshold, allocation fails with `AppError.StorageFull`.
- **Atomic Two-Phase Promotion**: Only after hardware encoder closing and verification that `fileSizeBytes > 0` is the staging file atomically renamed to `.mp4` and registered in Room with `SegmentStatus.COMPLETED`.

---

## 4. Startup Recovery & Reconciliation

The `StorageReconciler` runs at application initialization:
1. **Orphaned Staging Cleanup**: Any `.tmp.mp4` file on disk not belonging to an active recording session is recognized as an abandoned artifact from a killed process and safely deleted.
2. **Unindexed Footage Recovery**: Any completed `.mp4` on disk with non-zero size that lacks a database record is registered into Room as `RECOVERED` so user footage is never lost.
3. **Missing File Detection**: Any database record pointing to a file deleted externally is marked `CORRUPTED` to prevent playback crashes.
