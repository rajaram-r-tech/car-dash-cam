# Repository Assessment

## Document Information
- **Document Version:** 1.0
- **Assessment Date:** 2026-11-02
- **Assessor:** Senior Android Technical Architect & Lead Kotlin Engineer
- **Status:** Baseline Established / Greenfield Assessment

---

## 1. Repository Inventory & Verified Facts

A thorough inspection of the workspace (`c:\Users\rajar\Documents\DashCam`) was performed on 2026-11-02. The findings are categorized below, distinguishing verified facts from planned elements.

### 1.1 Existing File Structure (Verified Facts)
```
c:\Users\rajar\Documents\DashCam\
└── docs\
    ├── Android_Mobile_Dash_Camera_Antigravity_Prompt_Pack.docx (59,976 bytes)
    ├── PROJECT_RULES.md (12,704 bytes)
    └── antigravity-prompts\
        └── 00_PROJECT_RULES.md (12,704 bytes)
```

- **Project Status:** Greenfield repository. No existing Android Studio project files, Gradle configuration, or application source code currently exist.
- **Git Version Control:** Git is installed on the host system (`git version 2.50.1.windows.1` at `C:\Program Files\Git\cmd\git.exe`), but `.git` has not been initialized in this folder yet.
- **Application Code:** 0 source files (Java, Kotlin, XML, or Gradle).
- **Existing Tests:** None.
- **Existing Build/CI Scripts:** None.

### 1.2 Toolchain & Host Environment Inventory

| Component | Status | Details / Path | Notes & Action Required |
|:---|:---|:---|:---|
| **Host OS** | Verified | Windows 11 (AMD64) | Local environment shell: PowerShell |
| **Git** | Verified | v2.50.1.windows.1 (`C:\Program Files\Git\cmd\git.exe`) | Available for version control |
| **Java / JDK** | Not Detected in PATH | Standard paths checked (`Program Files\Java`, `AppData\Local`) | Must be configured/verified for P02 (Target: JDK 17 or 21) |
| **Android SDK** | Not Detected in Default Path | `AppData\Local\Android\Sdk` not found | Must point to valid Android SDK installation in `local.properties` for P02 |
| **Gradle / AGP** | Not Yet Scaffolding | None present | To be established in P02 |

---

## 2. Planned Baseline Specifications (P02 Targets)

Based on official Android platform requirements and the prompt pack baseline:

| Parameter | Planned Target | Rationale |
|:---|:---|:---|
| **Android Gradle Plugin (AGP)** | 8.7.x or latest stable 8.x | Compatible with Gradle 8.9+, JDK 17/21, and Android 15 (API 35) tooling |
| **Gradle** | 8.9+ | Modern configuration cache, version catalogs, stable daemon |
| **Kotlin** | 2.0.x / 2.1.x | K2 compiler, compose compiler plugin integrated |
| **Java Target** | Java 17 | Current standard for modern Android Gradle toolchains |
| **Minimum SDK (`minSdk`)** | API 29 (Android 10) | Provisional SRS target; provides scoped storage (`MediaStore.Video`), modern audio/camera APIs, and thermal listeners |
| **Target SDK (`targetSdk`)** | API 35 (Android 15) | Current Google Play requirement and platform baseline |
| **Compile SDK (`compileSdk`)**| API 35 (Android 15) | Access to latest foreground service types and camera contracts |
| **Application ID** | `com.cardashcam.app` (Placeholder) | Provisional ID to be maintained until final product naming |
| **UI Framework** | Jetpack Compose + Material 3 | Modern declarative UI, dynamic theming, glanceable driver UI |
| **Module Topology** | Single app module (`:app`) | Clean package separation (`feature`, `core`, `domain`, `data`) avoids multi-module overhead in MVP |

---

## 3. Existing Implementation Gaps

As this is a greenfield repository, all architectural components must be constructed in disciplined, sequential phases:

1. **Build Foundation:** No `build.gradle.kts`, `settings.gradle.kts`, `gradle/libs.versions.toml`, or `gradle-wrapper.jar`.
2. **Core Domain Model:** No entities, recording state machine, or repository contracts.
3. **Capture & Encoder Pipeline:** No CameraX or Camera2/MediaCodec implementations.
4. **Foreground Service & Lifecycle:** No FGS, notification channels, or background-start guardrails.
5. **Persistence & Scoped Storage:** No Room database, DAOs, or MediaStore resolvers.
6. **Telemetry & Sensor Layer:** No GNSS speed listeners or orientation sensors.
7. **UI Screens:** No Compose screens (Camera, Library, Settings, Onboarding).
8. **Requirement Baseline Artifact:** The primary approved SRS file (`Android_Mobile_Dash_Camera_SRS_v1.0.docx`) is not yet placed in `docs/requirements/`.

---

## 4. Key Constraints & Implementation Risks

1. **Hardware & Camera Diversity:** Android devices exhibit vast differences in camera sensor orientation, supported preview and record resolutions, hardware encoder color formats, and frame-rate stabilization.
2. **Mandatory Burned-In OSD Gate (P04):** Preview-only overlays are strictly prohibited. The timestamp and speed must be encoded directly into the video stream. If CameraX `CameraEffect` cannot reliably sustain 1080p@30fps without frame drops or high thermals, Camera2 + MediaCodec + EGL is required.
3. **OS Restrictions on Background FGS (API 31+ & API 34+):** Android prohibits starting camera foreground services from the background. Automatic recording on charging must be designed with an actionable notification fallback.
4. **Thermal Throttling & Sustained Capture:** Continuous 1080p encoding with GPS, screen on, and charging causes severe thermal buildup on phones mounted on windshields in direct sunlight.
5. **Storage Race Conditions & Loop Deletion:** Finalizing segment $N$, opening segment $N+1$, and evicting segment $0$ must be atomic and crash-resilient to avoid orphan files or corrupted storage metadata.
