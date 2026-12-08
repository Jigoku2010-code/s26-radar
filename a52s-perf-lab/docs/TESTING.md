# Validation record

Build host: Linux container, JDK 21, Gradle 8.14.3, AGP 8.7.3, Kotlin 2.0.21, Android SDK platform 34,
build-tools 34.0.0.

| Check | Result |
|---|---|
| Unit tests (parsers, stats/comparison, engine rules, JSON persistence): 25 tests | **pass** |
| Robolectric smoke test (API 34): launches `MainActivity`, waits for the first full diagnostic, opens all 8 tabs and checks each screen's content | **pass** |
| Android lint, debug + release (`abortOnError = true`) | **0 issues** (found and fixed a real crash risk: API-33-only PackageManager overloads with minSdk 30) |
| R8 minified release build | **pass**, 2.3 MB |
| `apksigner verify` | **Verifies**, APK Signature Scheme v2, RSA 4096 |
| `zipalign -c -p 4` | **pass** |
| `aapt2 dump badging` | package `dev.a52s.perflab`, minSdk 30, targetSdk 34, compileSdk 34, expected permissions only (no INTERNET) |
| Shizuku UserService survives R8 | **pass** (class present in release dex) |

## Not verified

- **No emulator or physical device was available.** The build container has no KVM, so the Android
  emulator cannot run, and no Galaxy A52s was attached. Installation on a device was **not** tested. The
  checks above (valid v2 signature, alignment, manifest/SDK levels, Robolectric launch) are the strongest
  checks possible without hardware.
- Real-device behaviour that must be confirmed on your A52s:
  - which sysfs files (cpufreq, thermal zones, UFS health) Samsung's SELinux policy lets an app or the
    shell user read;
  - whether One UI fills in `EXTRA_CYCLE_COUNT` and which Samsung fields `dumpsys battery` prints;
  - Shizuku binding and every privileged command (written against AOSP/Shizuku documentation, not
    executed on hardware);
  - whether O_DIRECT reads are honoured (otherwise the read figure is marked invalid by design);
  - Samsung settings intents (Device care launch, Motion smoothness). Every intent has a fallback.
- Benchmark repeatability is designed for (repetitions, CV, noise thresholds) but has only been unit-tested.
  Run the benchmark 2–3 times on the phone to see its real run-to-run variation.
- The app's own memory and battery cost on the phone are unmeasured. By design it does no work when closed
  (no services, jobs or wake locks). The Diagnostics tab shows its own PSS.
