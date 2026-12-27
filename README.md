# WutInspector

Android security inspection, local-first, for owned or explicitly authorized targets.

[Download signed APK](https://github.com/tanawutmalirum29-ux/WutInspector/releases)

## 0.1.0 — first prototype
- Dashboard and Android package-visibility-aware picker for installed launchable apps.
- Select an APK through Android's Storage Access Framework; no installation or execution.
- Read package/SDK/version/UID (installed only), declared/granted permissions, activities/services/receivers/providers with exported/enabled flags, current signing certificate SHA-256, APK SHA-256, split APKs, DEX/ABI/native filename inventory.
- No private data, root access, network payload, tokens, raw logs or broad storage permission. No Internet permission.
- Preview sanitized static findings and save a ZIP with manifest, metadata, capabilities, findings, summary and per-entry SHA-256; share only after saving.
- Thai/English navigation. Bounded APK import (512 MiB), ZIP entry count, safe names, cancellation and private temporary files.

## Install and build
Android 8.0 (API 26) or later. Test on your authorized device. Enable installation from the source as Android requires. The release signature is unique to WutInspector, compatible with subsequent builds using its pinned key.

```sh
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

Main builds automatically sign and publish a versioned APK through GitHub Actions if tests, lint, APK signature, alignment and metadata verification pass. Signing key material is held in Actions Secrets, never committed. Only the public certificate digest is stored in `signing/sha256.txt`. Increase versionName and versionCode for app changes.

## Scope and limitations
This release implements foundation and static analyzer, plus static report export. Package visibility limits installed picker to launchable apps and WutInspector; APK import is the alternative. Certificate digest is not an authenticity or malware verdict. Android PackageManager may reject malformed or incompatible APKs. Current UI uses native Android views (lightweight prototype); Compose, Room, foreground sessions, root capabilities, VPN metadata, runtime/file collectors, comparison and device benchmarks remain roadmap work, not simulated results. No root, device-wide logging, network intercept or private file access. See [development plan](DEVELOPMENT_PLAN.md).

## 0.1.1 — Studio preview
Architecture map (manifest/package/native observed, possible network capability inferred); Quick, Full and Developer report levels; explicit completed session attachment. The session records user-reported markers with timestamps, device-wide RAM/connectivity (not target app traffic), pause/resume/stop, recovery and separate JSONL export. A foreground notification keeps recording visible. Import a single APK or a bounded unambiguous APK set with base/split inventories; split merge/installation is not performed; unresolved signatures and manifest scope are explicit. A separate owned `fixture` app supports real device tests. Expanded roadmap and limitations are in DEVELOPMENT_PLAN.md and docs/.
- Bounded Advanced DEX structure: class and package declarations, method/reference counts, ELF fixed headers; no method bodies, raw strings, inferred source or call graphs. Search the observed class/component inventory.
- Isolated local project snapshots, comparison of compatible static evidence, ZIP comparison export. Optional fixed Root UID capability probe; never reads target private data.
- Still pending: full symbols/JNI/call graph, resource/layout indexing, custom screenshot redaction/attachment, per-target runtime and network endpoint collectors, filesystem observations and physical Root/non-root benchmarks. These are not represented as completed or fabricated.

## 0.1.2 — single-flow export fix
1. Open the app and tap an installed app (or import an APK).
2. It analyzes the target and saves a private report automatically.
3. Tap **Export ZIP**. A verified Developer Package is created first, then copied to `Downloads/WutInspector` on Android 10+ and passed to the Android share sheet. No document picker is required. Phone models with Android 8/9 can share the verified private ZIP; public Downloads publication is not available on those APIs without a different storage flow.
4. Optional **Record a test** opens the selected app and starts a visible foreground session. Use its notification to mark actions and stop. Return to WutInspector and tap **Stop and export ZIP**. Only the session associated with that scan is included; manual markers and device-wide RAM/connectivity are not target-process traces.
5. More settings, Root, projects, and alternate report modes remain under **More** / **Details & options**.

Reports survive activity recreation; export archives are atomically prepared and checksum-verified before sharing. A failed copy to public Downloads does not discard the already-prepared private ZIP. See the Android CI device checks for actual report recreation, provider, Downloads and foreground-session tests.

## 0.1.3 — evidence quality and TXT export
- The linear workflow remains. Use **Export TXT for ChatGPT** to create a verified UTF-8 text report (up to 4 MiB), or **Export ZIP** for the full report.
- Session summaries now report actual event counts, user markers, device-wide RAM/connectivity, recorded time range, gaps and limitations. Native header inventory no longer repeats DEX data. Static resources are counted from ZIP categories; obfuscation indicators are bounded name-sample inferences, not a decompilation.
- Optional **More → Android usage observation**: enable for the next session and explicitly grant Android Usage Access. After a completed unpaused session, WutInspector requests only selected-package lifecycle type/time and UID-level coarse aggregate Wi-Fi/mobile traffic where Android permits it. This is not exact target app traffic, endpoint discovery, or internal method tracing; short sessions may have no usable OS network buckets. Denial/revocation/pause/interruption produce explicit unavailable results. No root collector, credentials or private app data.
- Under **Details & options**, compare two completed same-target sessions, or review two authorized screenshots and apply opaque redaction. Only the reviewed numeric/status comparison is attached; no source images, image text, filenames, or automatic capture.
- Root grant is a separate timestamped capability observation, not evidence that a privileged scan occurred. Owned-app runtime profiling should be implemented in the owner's debug source build rather than extracting other apps' internals. Call graph, method bodies, full ELF symbols/JNI, precise per-process metrics and private filesystem/endpoint tracing are not claims of this app.

The separate owned fixture also has **Start diagnostics / Stop diagnostics** that records its real process CPU, PSS, own native-thread count, instrumented counter/lifecycle and a controlled test file's size change. It exports its own local JSON explicitly. This demonstrates source-level instrumentation for apps you own, not external process memory or filesystem inspection. See [owned telemetry guide](docs/owned-telemetry.md).
