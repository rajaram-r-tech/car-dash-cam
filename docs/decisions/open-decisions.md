# Open Decisions & Provisional Parameters

## Document Information
- **Document Version:** 1.0
- **Status:** Active / Open Decisions Register
- **Scope:** Tracks provisional assumptions requiring project owner confirmation

---

## 1. Unresolved Decisions Register

The following items are provisional proposals derived from the prompt pack baseline. They are isolated in architecture configuration and must not be treated as final approved requirements until confirmed by the project owner.

| Decision ID | Topic | Provisional Proposal | Status | Impact / Isolation Strategy |
|:---|:---|:---|:---|:---|
| **DEC-001** | Final Application ID & Package Name | `com.cardashcam.app` / "Car DashCam" | Open | Centralized in Gradle namespace and `BuildConfig`; easy to refactor before initial release. |
| **DEC-002** | Minimum SDK Confirmation | API 29 (Android 10) | Provisional | Isolates Scoped Storage and MediaStore APIs; will not be raised without approval. |
| **DEC-003** | Target & Compile SDK Versions | API 35 (Android 15) | Provisional | Validates current Play Store requirements and foreground service types. |
| **DEC-004** | Camera Capture Pipeline Stack | CameraX vs. Camera2 + MediaCodec + EGL | Gate at P04 | Abstracted behind `CapturePipeline` domain interface; decided via spike benchmarks. |
| **DEC-005** | Supported Video Quality Profiles | 1080p@30fps (Default), 720p@30fps (Fallback) | Provisional | Handled via capability enumeration in P07; no hardcoded resolutions. |
| **DEC-006** | Segment Duration Options | Default: 3 minutes; Choices: 1, 3, 5, 10 min | Provisional | Configured in DataStore preferences; isolated in domain configuration. |
| **DEC-007** | Power Disconnect Shutdown Grace | Default: 30 seconds; Choices: 0, 30, 60 sec | Provisional | Configured in DataStore preferences; isolated in `PowerAutomationManager`. |
| **DEC-008** | Inclusion of "Should" Features in MVP | Audio, Still Photo, Compass included as toggles | Provisional | Audio defaults OFF; compass hides when sensor missing; photo capture non-blocking. |
| **DEC-009** | Storage Reserve Thresholds | Warning: 15% / 3 GB; Critical Stop: 5% / 1 GB | Provisional | Configured as constants in `StorageMonitor`; adjustable via configuration. |
| **DEC-010** | Certified Physical Reference Device Matrix | Low/Mid/High Android OEM families | Open | Awaiting confirmation of physical test devices available to the team. |
| **DEC-011** | Physical SRS Document Placement | Expected at `docs/requirements/Android_Mobile_Dash_Camera_SRS_v1.0.docx` | Pending Owner Action | Requirements currently extracted from prompt pack. |
