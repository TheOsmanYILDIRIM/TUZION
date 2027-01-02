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

## Permanent APK signing (direct Android updates)

The ordinary CI APK is for development only; hosted runners may generate different debug signing keys. The **Android signed update APK** workflow runs only on this repository's main branch, builds an unsigned release, aligns it, signs it with the persistent PKCS#12 key, and checks the pinned certificate, package ID and increasing versionCode before publishing an artifact. It never substitutes a debug key. Pull requests never receive these signing secrets. Use the signed artifact for all future direct updates, not the debug artifact.

One-time setup on a trusted local machine with JDK 17, OpenSSL and authenticated GitHub CLI (`gh auth login`). Keep the key and its password backed up securely. Never commit either, send them in chat, or generate a replacement key for an update.

```bash
umask 077
mkdir -p "$HOME/.tuzion-signing"
key="$HOME/.tuzion-signing/tuzion.p12"
# Run only if there is no existing TUZION release key; keytool prompts for a password.
test -f "$key" || keytool -genkeypair -storetype PKCS12 -keystore "$key" \
  -alias tuzion -keyalg RSA -keysize 3072 -validity 10000 -dname "CN=TUZION"
# Confirm this is the intended key before configuring repository secrets.
keytool -list -v -keystore "$key" -alias tuzion
repo=TheOsmanYILDIRIM/TUZION
base64 -w 0 "$key" | gh secret set TUZION_KEYSTORE_B64 --repo "$repo"
# Enter the same PKCS#12 password when prompted; it is not printed.
gh secret set TUZION_KEYSTORE_PASSWORD --repo "$repo"
fingerprint="$(keytool -exportcert -keystore "$key" -alias tuzion | openssl dgst -sha256 -r | cut -d' ' -f1)"
gh variable set TUZION_SIGNER_SHA256 --repo "$repo" --body "$fingerprint"
```

After the workflow has been merged to main and secrets configured, run it from the Actions tab on main. Check the published certificate SHA-256 and archive provenance. Keep the same key and dedicated workflow run-number sequence; do not reset or rotate them casually. The installed app can update only if its signing identity matches and its versionCode is not higher. If an earlier debug APK uses another key, Android will reject a direct update; back up any user media metadata/settings before a one-time uninstall/reinstall. No existing user data is removed automatically by this workflow.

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


## Fast update and verification policy (2027-01-01)

Routine PR changes run the complete existing JVM/app unit tests, lint, wrapper/SDK integrity checks and debug build. The main-branch signed workflow independently runs the same tests/lint and builds, aligns, signs and verifies the release APK with the existing permanent certificate and increasing versionCode. No redundant automatic debug build on main; no alternative application ID or development signing identity is distributed. Install the signed update directly over the existing app. Gradle dependency caches speed repeat jobs; signing secrets and signed output are not cached.

Emulator smoke is opt-in: request the `emulator` PR label for critical rendering/lifecycle changes or dispatch Android foundation CI with `run_emulator=true` and the appropriate suite. Its dependent reusable job downloads the same run's already verified debug APK, checks source commit/run provenance and SHA256 before installing, and never invokes Gradle. All existing smoke suites and assertions remain available; the default is the unified editor suite. Rerun a failed emulator job without rebuilding successful upstream jobs. These internal debug APKs are never user updates. Emulator failures must be recorded, not presented as passes; distinguish test harness failures from app defects. Routine signed updates may be delivered for the user's manual phone visual/usability check once mandatory technical checks pass. Real phone visual approval, FPS/power and full emulator regression remain separate, explicitly unverified until performed. No weakening of required test, lint, package, version or signing checks.


## Visual identity and editor layout
Approved user-selected 03 / Tek akış (two wind-bent leaves) is rasterized from the supplied SVG into adaptive foreground/background resources. Foreground Git blob 1e76b255fc5de2a5a9e07049fbdc09375e165a3e; background 72f975ccb51c85da55b3fb06dd0e5662fd1e5da5. No package, signing or data changes. Launcher masking is system-managed. Dark/light navy and violet palette, lazy gallery with a bounded 8 MiB in-memory 320 px thumbnail cache (original editor decode size unchanged), visible icon/label tools with narrow two-row fallback, compact standard Material slider touch targets and grouped grading, existing source-space viewport/camera/paint/selection semantics preserved. UI-only optional suite captures actual landscape-source gallery/editor screenshots and checks toolbar/thumbnail; its command has a 240s deadline and job 12min ceiling, separate from unchanged animation regression suites. Manual device acceptance remains separate from mandatory CI.
