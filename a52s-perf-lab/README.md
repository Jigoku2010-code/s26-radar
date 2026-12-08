# A52s Perf Lab

A diagnostic and optimisation tool for the **Samsung Galaxy A52s 5G** (SM-A528B), also usable on the
A52 4G/5G. It measures **why** the phone is slow before it suggests anything. Every recommendation is
tied to a measurement from your phone and says what it changes, the expected benefit (computational or
only perceived), the risks, and how to undo it. No root needed. No internet permission.

- Release APK: `dist/A52sPerfLab-1.0.0-release.apk` (signed, minSdk 30 / targetSdk 34)
- Research: [docs/RESEARCH.md](docs/RESEARCH.md) · Architecture & capability matrix: [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) · Validation: [docs/TESTING.md](docs/TESTING.md)

## Install

1. Copy `A52sPerfLab-1.0.0-release.apk` to the phone (USB, cloud drive, or `adb install`).
2. Open it in My Files. When asked, allow "Install unknown apps" for My Files. Play Protect may warn
   because it does not know the app; choose "Install anyway".
3. Or from a PC: `adb install dist/A52sPerfLab-1.0.0-release.apk`

SHA-256 of the APK is in `dist/SHA256SUMS`.

## Permission setup (each step is optional and unlocks more diagnostics)

| Step | Why | How |
|---|---|---|
| Usage Access | per-app background-service time, last use, per-app storage/cache | Overview ▸ "Grant Usage Access" ▸ A52s Perf Lab ▸ Allow |
| Shizuku | per-process RAM/CPU, thermal sensors, launcher jank, app start times, reversible advanced actions | Install **Shizuku** (Play Store or github.com/RikkaApps/Shizuku). Settings ▸ About phone ▸ Software information ▸ tap Build number 7× ▸ Developer options ▸ **Wireless debugging** on. In Shizuku: "Start via Wireless debugging" ▸ pair using the notification. Back in A52s Perf Lab: Overview ▸ "Grant Shizuku permission". Shizuku must be restarted after each reboot. Turn Wireless debugging off when done. |
| WRITE_SECURE_SETTINGS (alternative to Shizuku for animation scales only) | change animation scales with rollback | PC: `adb shell pm grant dev.a52s.perflab android.permission.WRITE_SECURE_SETTINGS` |

Not requested on purpose: internet, location, all-files access, accessibility, notification access.
None of them would improve the diagnosis enough to justify the access.

## First full diagnostic (about 25 minutes)

1. Charge to above 50 %, **unplug**, let the phone sit for 10 minutes so it is cool (< 35 °C), and turn
   power saving off.
2. Open the app. The first diagnostic runs automatically. Grant Usage Access (and Shizuku if you want the
   deep view), then tap ⟳ to re-run.
3. **Overview** shows the bottleneck map (storage, memory, thermal, CPU limits, sustained performance,
   background apps, battery). Grey means not measured yet.
4. **Benchmark** ▸ enable everything, set *Sustained* to **10 min**, label it `baseline`, Start. Keep the
   screen on and the app open. The first run becomes the baseline automatically.
5. With Shizuku: **Benchmark ▸ Launcher smoothness test**. Start, then use the home screen for 20 s,
   come back and tap Read result.
6. Tap ⟳ again so the engine uses the sustained-load result, then open **Optimise**. Work from the top:
   critical and high items first. Each card has evidence, steps and buttons that open the exact
   settings page.
7. After a change (or a group of related changes), restart if the card says so, wait 5 minutes, and
   run the benchmark again with a new label. **Benchmark ▸ Latest vs baseline** shows each metric as
   better, worse or within noise.
8. **Reports** ▸ export a Markdown report. Every change the app made is listed in the change log with
   a one-tap **Roll back**.

## What it can and cannot do

| | Examples |
|---|---|
| **Diagnose (no special access)** | exact model/variant, Android/One UI/patch, kernel, CPU layout and frequency caps (if readable), RAM/swap, storage free/filesystem, battery temperature/voltage/capacity *estimate*, thermal status and headroom, animation scales, refresh rate, live wallpaper, accessibility services, battery-optimisation exemptions, boot receivers, booster apps |
| **Diagnose (Usage Access)** | apps with long background services, unused apps, per-app storage and caches |
| **Diagnose (Shizuku)** | per-process RAM and CPU, zRAM usage, all thermal sensors and throttling flags, launcher jank, disk write latency, standby buckets, Samsung battery fields, cold-start times |
| **Change automatically (after confirmation, logged, reversible)** | animation scales; disabling reviewed preinstalled packages that were *measured* consuming resources; ART background optimisation; clearing all caches (not reversible, cache only) |
| **Guided (opens the exact screen)** | storage cleanup, deep sleeping apps, battery optimisation, RAM Plus A/B test, motion smoothness, wallpaper, accessibility, developer options, power saving, updates |
| **Impossible without root / not exposed by Android** | flash wear/health on Samsung, other apps' wakelocks, CPU governor/thermal tuning (also deliberately out of scope: no overclocking, undervolting or thermal bypass) |

## Build from source

Requirements: JDK 17+ (21 tested), Android SDK platform 34 + build-tools 34.0.0.

```bash
echo "sdk.dir=/path/to/Android/Sdk" > local.properties
./gradlew testDebugUnitTest lintRelease   # tests + lint
./gradlew assembleRelease                 # needs keystore.properties, see below
```

### Release signing

The keystore is **not** in the repository. Create `keystore.properties` in the project root:

```
storeFile=signing/a52s-perflab-release.jks
storePassword=…
keyAlias=perflab
keyPassword=…
```

Without it, `assembleRelease` produces an unsigned APK. To create your own key:
`keytool -genkeypair -keystore signing/a52s-perflab-release.jks -storetype PKCS12 -alias perflab -keyalg RSA -keysize 4096 -validity 10000`

**Back up the keystore and its password** (password manager plus an offline copy). Android only accepts
updates signed with the same key. If the key is lost, you must uninstall the app (losing its history)
before installing a build signed with a new key.

Verify an APK: `apksigner verify --verbose --print-certs app-release.apk`. The release certificate's
SHA-256 is listed in `dist/SHA256SUMS`.
