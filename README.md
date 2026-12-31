# TUZION / TÜZION

High-performance, extensible live wallpaper engine for Android. Public, original MIT project. This foundation is a launcher shell only; it does not yet install a live wallpaper or render effects.

## Build

- Android SDK compile/target 37 (Android 17 stable; Google Play's current floor is 36 since August 31, 2026); provisional min API 28.
- AGP 9.4.0, Kotlin JVM and Compose compiler 2.5.0 (AGP built-in Android Kotlin), Gradle 9.9.4, JDK 17 (CI Temurin), Build Tools 36.0.0; Compose BOM 2026.09.00, Activity Compose 1.12.4. Exact dependencies in the version catalog; no mandatory native binary.
- Gradle 9.9.4 includes December security fixes. It meets AGP's Gradle minimum 9.6.0 but exceeds Kotlin 2.5.0's fully tested Gradle maximum 9.8.1; Kotlin permits newer releases with possible warnings. Treat actual CI as the integration gate, not the documentation alone.
- Install JDK 17 and Android SDK platform 37 / Build Tools 36.0.0, accept SDK licenses via the standard Android SDK manager, configure ANDROID_HOME or local.properties (ignored). Run:

```sh
./gradlew :core:domain:test :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

Windows: use gradlew.bat. APK: app/build/outputs/apk/debug/app-debug.apk. This debug artifact is not a release. The foundation has no domain/test implementation yet; a NO-SOURCE unit task is not proof of executed tests. CI publishes APK, SHA256SUMS, commit provenance and available reports. No secrets or publishing credentials required.

Toolchain references checked 2027-01-01: [AGP 9.4](https://developer.android.com/build/releases/agp-9-4-0-release-notes), [Kotlin compatibility](https://kotlinlang.org/docs/gradle-configure-project.html), [built-in Kotlin](https://developer.android.com/build/migrate-to-built-in-kotlin), [Compose setup](https://developer.android.com/develop/ui/compose/setup-compose-dependencies-and-compiler), [Android 17](https://developer.android.com/about/versions/17), [Play target requirement](https://developer.android.com/google/play/requirements/target-sdk), [Gradle checksums](https://gradle.org/release-checksums/), [Gradle 9.9.4 security notes](https://docs.gradle.org/9.9.4/release-notes.html), [Activity releases](https://developer.android.com/jetpack/androidx/releases/activity). Official Gradle wrapper scripts/JAR from gradle/gradle v9.9.4 are Apache-2.0; upstream license retained in gradle/wrapper/LICENSE and script/JAR notices retained. Original TUZION code is MIT; third-party dependencies retain their own licenses.

## Architecture contract (approved direction; proposed API signatures)

Dependency direction: :app -> :core:domain (pure Kotlin/JVM, no Android or renderer dependency). A3 owns domain source/tests. Future platform/render/video/storage/native modules depend inward on immutable domain/contract models, never on the Compose UI; app composes implementations. Native experiment is isolated, not included by the Android build. No native runtime required for baseline.

- Immutable scene snapshot: asset identifiers/URI references, crop anchors, effect IDs and validated finite parameters, quality policy and revision; no Surface, GL handle, mutable collections or Java/native pointers. UI/playlist changes submit a new snapshot; the renderer owns GPU state. Proposed ImageRenderer operations attach(surface, generation, width, height), resize, submit(snapshot), draw(monotonicTime), detach(generation), close; future VideoEngine prepare(localUri, mode), attachOutput, play/pause, seek, repeat, detach, close and decoder/first-frame/error events. These are design boundaries, not implemented interfaces.
- WallpaperService will be declared only when implemented: exported system-bound service with android.permission.BIND_WALLPAPER on the service (not requested by app), android.service.wallpaper.WallpaperService intent action and android.service.wallpaper metadata XML. Current manifest has only launcher activity, no permissions, no internet, no wake lock, no exact alarm, no fake service. Future imports via SAF/photo picker with appropriate persisted URI access; local-first, no account. Avoid broad storage permissions. EN default and TR resources; no text hardcoded in UI.
- Lifecycle per engine (preview and actual separate): valid generation + visible + interactive policy + not destroyed. Surface changes invalidate stale queued work; teardown synchronizes with owner thread, no render after destruction. Static images one-shot, dirty-only redraw; motion 30 fps, saver 15, 60 opt-in (targets, not measured). Hidden: stop frames, decode and sensor subscriptions. Thermal/power events, no polling or wake locks. One output surface producer at a time, release/detach previous producer before handoff.
- GLES 3 raster/shaders for image effects; preserve final surface resolution, optional bounded intermediate downsample only with quality validation. Video Media3 hardware-decoder-first direct surface; composed video uses separate SurfaceTexture with external texture and no CPU readback. Video FPS/resolution via selected source variants or offline transcode later, not just skipping rendered frames. Static fallback on unsupported content. No Vulkan/wgpu in P0. Shader GPU work independent of CPU language.
- Wide crop P0: cover scale max(viewW/imageW, viewH/imageH); visible source width viewW/scale, crop X = clamped interpolated start/end anchor * (imageW - visibleWidth). Invalid/no launcher offsets -> configured fixed anchor, no forced scrolling; recompute on resize, test OEMs. Home/lock behavior controlled by Android/launcher; no Xiaomi promise.
- Mixed playlists and deterministic pure reducer in domain; event-driven reconciliation on visible/resume and supported triggers; no background polling or default exact alarms. Persist settings/state with explicit schema and recovery; no silent rule side effects. User controls per-item crop/quality, effect stack, preview, source video quality and EN/TR.
- Optional native CPU backend: Rust first candidate; versioned C ABI with fixed-width fields, explicit length/caller-owned buffers and error codes, opaque per-instance handles, create/evaluate/reset/destroy, no cross-ABI unwind or shared allocator, parity golden tests and Kotlin fallback for ordinary initialization/error cases. Native crashes are not catchable in Kotlin. Blood isolated proof only, never a mandatory dependency. No execution of downloaded code. Declarative .tuzfx packs restricted to bounded schema and host built-in kernel IDs initially; restricted shader tier requires separate explicit safety review. Reject untrusted paths, oversized archives, unknown kernels and invalid params; no native plugins in P0.
- Verification gates: deterministic unit tests, lint and debug build; emulator lifecycle and screenshots separately; physical device FPS/energy/thermals separately. No visual approval or battery claim from CI alone.

## Roadmap

| Priority | Scope |
| --- | --- |
| P0 | Local import, native Compose library/preview/settings, static wallpaper and wide start/end crop, simple GLES transitions, direct video loop, lifecycle/power gates, mixed playlists, deterministic rules and static fallback. |
| P1 | Composed video and photo effect stack: particles, masks, wind/water, depth/parallax, lighting/color; per-item quality and crop, touch/sensor opt-in, source video variants/offline transcode, event-based triggers, perf instrumentation. |
| P2 | More complex effects and automation, safe declarative pack evolution, restricted shaders after review, optional Rust acceleration if measured, Blood experiment only after parity/toolchain/device gates, Vulkan/wgpu only if justified. |

Research evidence: issues #1–#3; assigned foundation #4. No feature is considered implemented merely because listed here.
