# Perf Lab 2 – Galaxy A52s 5G and Galaxy A23 5G

Version 2 of the two Perf Lab apps, built from one code base with one build flavor per phone:

| APK | Phone | App id | Signed with |
|---|---|---|---|
| `dist/A52sPerfLab-3.0.0-release.apk` | Galaxy A52s 5G (also A52 5G / A52) | `dev.a52s.perflab` | the v1 A52s key (installs as an update) |
| `dist/A23PerfLab-3.0.0-release.apk` | Galaxy A23 5G (also A23 4G / Japanese A23) | `dev.a23.perflab` | the v1 A23 key (installs as an update) |

You can check the files against `dist/SHA256SUMS`.

## What's new in 3.0 – one screen, tests first, then fixes

The app is now **one screen** with three parts, top to bottom:

1. **Check your phone.** First, connect Shizuku once (guided, step by step). Then: *Full scan*, *Battery check*
   (2 runs of 40 s: one above 60 %, one below 30 %) and *Heat check* (5 min). Only tests whose result changes
   what you are told to do are kept.
2. **Fix.** One step is open at a time. It says what is wrong on your phone and gives numbered instructions.
   Each instruction has its own button that does the change (after a confirmation that says what you lose and
   how to undo it) or opens the exact Settings page. Then tap **"I've done this – check"**: the app re-scans and
   marks the step **Fixed ✓** only when the problem is no longer measured. There are no tick-boxes.
3. **What cannot be fixed by software.** What is permanent on this phone (Android version growth, memory size,
   battery wear, storage wear), in plain words.

Everything else (raw numbers, the old tabs, the background table, the test runner, reports) is under
**⋮ ▸ Expert data**. **⋮ ▸ Undo changes** lists every change the app made, with one-tap undo.

- **"Stop N apps that run without you using them"** merges the background audit and the restart churn into one
  list of named apps. Each app has one button: **Disable** (only for reviewed, safe-to-disable system packages,
  with what you lose) or **Restrict** (the same switch as Settings ▸ Apps ▸ the app ▸ Battery ▸ Restricted).
  Emergency alerts, authenticators, Find My Mobile, Knox, phone and messaging are never offered.
- **Buttons only open official screens.** Every "Open …" button uses a documented `android.provider.Settings`
  action (Settings, Developer options, Storage, Battery saver, App info of that exact package). Samsung menu
  paths in the text are from Samsung's own support pages (see `docs/RESEARCH.md` §6). The bug where a
  Background row opened an unrelated app's info is fixed: App info opens only for a single, real app.
- Steps no longer point to other pages; each step contains everything needed to do it.

## What changed from v1

v1 showed many numbers and general advice. v2 answers one question: **why is this phone slower than
when it was new, and what can be done about each cause?** The first screen is a **Verdict**. Every
possible cause is put into exactly one group:

1. **Fixable now**: ordered steps, each with a button where Android allows one, and a way to check that it worked.
2. **Permanent on your phone**: what changed for good and why it can't be undone, for example OS growth after
   updates on a phone that can't be downgraded, flash wear, battery wear, or the end of security updates.
3. **Checked and NOT a cause**: measured, and found not to be a problem on this phone.
4. **Not determined yet**: what still needs a test or access, and how to get it.

Every finding shows **then** (the state when new: first API level, first-boot estimate, post-restart
baseline, design values), **now** (measured), **why** (the mechanism, with a source), **evidence** (the
raw lines it was read from), **steps** and **verify**.

### What it looks at that Settings doesn't show

These come from Android's own diagnostic services, read through Shizuku. See RESEARCH.md for the sources.

| Look | Why it matters |
|---|---|
| **Storage maintenance** (`dumpsys mount` "Last maintenance", f2fs dirty/free segments) | TRIM and f2fs garbage collection only run when the phone is **idle and charging**. People who top up while using the phone never trigger them. A 2026 study of 10,000 phones found 30 % severely fragmented. The app can run Android's own job on demand (`sm idle-maint run`). |
| **Uncompiled apps** (ART compiler filter per app) | After every system or app update, apps run on the interpreter/JIT until the "bg-dexopt" job runs. That job also needs idle + charging. The app can run it on demand. |
| **Background audit** (`batterystats -c`: per-uid CPU by process state, wakelocks, alarms, jobs, wake-ups) | Shows which apps and **system features** use CPU while you're not using them, compared with how much you use them. About 50 Samsung, Google and carrier components are named in plain words (for example "Customization Service", "Nearby device scanning"), with how to switch them off and what you lose. |
| **System-process growth since the last restart** (system_server size vs your own post-restart baseline) | Academic studies of Android aging found that slowdown with uptime comes from system processes growing. A restart resets it. |
| **App freezer** (`use_freezer` in activity settings) | Android 11+ can freeze cached apps so they use no CPU. Samsung's default varies by firmware, so the app reads it and offers to switch it on. |
| **Developer-option leftovers** (animation scales, debug props, "Don't keep activities", background process limit, forced 4x MSAA, …) | Settings left over from tutorials or debloat guides that make the phone slower. Each can be reset. |
| **Battery-voltage limiter test** (Benchmark ▸ battery test) | A worn battery sags under load, and the Qualcomm BCL limiter then caps the CPU. The test compares CPU speed at high and low charge, measures internal resistance, and checks which limiters are active. A battery swap fixes this; nothing in software does. |
| **Flash wear** (JEDEC life estimate, if Samsung's SELinux lets the shell read it) | Wear is permanent. The app tells you whether it is anywhere near the level where it matters. |
| **Security patch level** | Both phones are out of, or close to the end of, security support. One unpatched bug (CVE-2026-0073) matters for how you start Shizuku: see below. |

### "Does uninstalling apps help?"

**Only for apps that actually run.** That claim is popular, Samsung's own tips repeat it, and v1 repeated
it without checking. There is no controlled evidence that an *installed but idle* app slows a phone. It
costs storage and nothing else, because Android doesn't load an app until something starts it. What costs speed
is an app or feature that **runs in the background**: CPU time, wake-ups, alarms, jobs, and memory that pushes
your other apps out. v2 measures exactly that since the last full charge. The Background tab lists the apps
that cost more than you use them, and tells you how many installed apps did nothing at all (removing those
won't make the phone faster).

## Shizuku – what it is, whether it is safe, whether it helps

- **What it is:** an open-source app ([github.com/RikkaApps/Shizuku](https://github.com/RikkaApps/Shizuku), on
  Google Play) that lets an app you approve run commands with **ADB shell** rights. These are the same rights you
  get when you plug the phone into a computer with USB debugging. **This is not root.**
- **What it can and can't do:** with Shizuku, Perf Lab can read `dumpsys` diagnostics, run Android's own
  maintenance and compile jobs, change settings, and disable apps. Neither Perf Lab nor Shizuku can read other
  apps' private data: the Android sandbox and SELinux still apply. It stops at every reboot.
- **Is it secure?** It is mature and widely used. The real risk is **how you start it**. Starting it with
  *Wireless debugging* is affected by **CVE-2026-0073**, a wireless-ADB authentication bypass that was fixed in
  the 2026-05-01 security patch. The **A52s** stopped getting security updates in October 2025, so it will
  never get that fix. **On the A52s, start Shizuku over USB** (from a computer: `adb shell sh
  /sdcard/Android/data/moe.shizuku.privileged.api/start.sh`). Then turn Wireless debugging off. The app checks
  your patch level and tells you which way is safe on your phone.
- **Will it change things in the direction you want?** Shizuku itself does nothing to speed. It is what lets
  Perf Lab **see** the causes listed above, and run the fixes Android normally keeps for itself (storage
  maintenance, compiling, freezer, resetting debug settings). Without it, v2 still works but most findings say
  "not determined yet". Every change asks first and can be undone from Reports ▸ change history.

## What is likely permanent, per phone

The app decides this from measurements on *your* phone. These are the expectations from research:

- **A52s 5G** (launched on Android 11, now on 14 / One UI 6.1, the last update): the OS is about 3 major versions
  larger, Samsung blocks downgrades, and security support ended in October 2025. Battery wear is the most likely
  *hardware* cause of slowdown. A battery replacement is the one repair that can bring back speed, and the
  limiter test tells you whether it would.
- **A23 5G** (launched on Android 12, eligible for 15 / One UI 7, the last update): the same OS growth on a 4 GB
  phone. That is why apps are killed and reopen slowly, and only RAM headroom can fix it, which software can't
  add. Freeing system memory by switching off features that measurably run is the best you can do.
- **On both:** the chip itself does not get measurably slower with age (NBTI aging is absorbed by design margins).
  The app lists this as *not a cause*. Flash wear is permanent but usually far from mattering.

## Safety rules (unchanged)

Nothing is deleted, cleared, disabled or uninstalled automatically. Each action has a confirmation dialog and a
rollback. Thermal protection, security features and Game Optimizing Service are never touched. No overclocking,
undervolting, root or factory reset.

## Honesty about testing

Unit tests (48 per flavor), Robolectric smoke tests and lint pass for both flavors. **Neither app has been
run on a real A52s or A23.** The dumpsys formats come from AOSP 14 source. Samsung firmware can differ, and
when a format doesn't match, the finding falls back to "not determined" rather than guessing.
**Not implemented:** a no-Shizuku fallback using `pm grant … android.permission.DUMP`. It is unverified on Samsung.

## Build

```
# keystore.properties (not committed): a52s.storeFile/storePassword/keyAlias/keyPassword, same for a23
./gradlew testA52sDebugUnitTest testA23DebugUnitTest lintA52sRelease lintA23Release
./gradlew assembleA52sRelease assembleA23Release
```

See `docs/RESEARCH.md` (sources and evidence), `docs/ARCHITECTURE.md` and `docs/TESTING.md`.
