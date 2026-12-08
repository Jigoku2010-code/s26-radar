# Research notes – Galaxy A23 5G: memory, crashes, slow app opening

Scope: why a Galaxy A23 5G runs out of memory, why apps "crash" and why they open slowly; which causes
are measurable from an app; and which interventions have real evidence. Evidence labels used below:

- **[DOC]** official documentation (AOSP / Android Developers / Samsung)
- **[VERIFIED]** independently reproduced or multiply reported with data
- **[REPORTED]** user/forum reports without controlled measurements
- **[HYPOTHESIS]** plausible, to be tested with this app's A/B benchmark
- **[REJECTED]** popular but unsupported or harmful

Limitation of this research: it was done from a build container. Community claims come from Samsung
Community posts and press coverage, not from controlled tests.

## 1. The device (do not assume – the app reads it)

| Item | Galaxy A23 5G | Source |
|---|---|---|
| Model | SM-A236B (global), SM-A236U/U1 (US), SM-A236E/M, SM-A2360 (China); Japan: SM-A233 / SC-56C / SCG18 (different chip) | GSMArena, Samsung regional pages [DOC] |
| SoC | Snapdragon 695 5G (SM6375, 6 nm) | Samsung US spec sheet [DOC] |
| CPU | 2× Kryo 660 Gold (A78) 2.2 GHz + 6× Kryo 660 Silver (A55) 1.7 GHz | Qualcomm spec [DOC] |
| GPU | Adreno 619 | GSMArena |
| RAM | **4 GB** in most markets (SM-A236B 64 GB); 6/8 GB variants exist in some regions | Kimovil, Samsung Saudi page – sources disagree, so the app reads it |
| Storage | 64/128 GB + microSD | Samsung |
| Battery | 5000 mAh (typical) | Samsung Ireland page |
| Display | 6.6" FHD+ LCD, 120 Hz (Japanese model 60 Hz) | Samsung US spec sheet |
| Software | Launched Android 12 / One UI 4.1. Samsung lists the A23 5G as eligible for One UI 7 (Android 15); rollout varied by region and carrier (US units from July 2025; some carrier units were still on One UI 6.1 in Sept 2025). The A23 4G is not on that list. | Samsung One UI 7 upgrade page, SamLover, Samsung Community |

The app reads model, Android/One UI version, RAM and storage from the phone. Only design battery capacity
and expected CPU clocks come from the catalogue, so it can say "capped" or "estimated x % of design".

**Why this phone runs out of memory:** with 4 GB RAM, the kernel and One UI take roughly half before any
user app runs, and current versions of messaging, social and browser apps each use 200–600 MB. The
low-memory killer (lmkd) then kills cached apps, so returning to an app restarts it (slow, and loses
state), and under heavy pressure it kills perceptible or even foreground apps, which looks like a crash.
Samsung Community threads on 4 GB Galaxy A models report exactly this after newer One UI versions,
with 6/8 GB variants unaffected [REPORTED].

## 1a. Telling memory kills, crashes and freezes apart

- **[DOC]** `ApplicationExitInfo` (API 30+) records why each process ended: `REASON_LOW_MEMORY` (killed by
  lmkd under memory pressure), `REASON_CRASH` / `REASON_CRASH_NATIVE`, `REASON_ANR`, etc., with the
  process importance and PSS at death.
- **[DOC]** Not every device reports `REASON_LOW_MEMORY`. Apps must check
  `ActivityManager.isLowMemoryKillReportSupported()`. On devices without it, memory kills appear as
  `REASON_SIGNALED` with status `SIGKILL`. The app counts those only on such firmware, and labels the
  count approximate, because SIGKILL has other causes too.
- An app can only read **its own** history. The system-wide list is in `dumpsys activity exit-info`,
  which needs the shell user (Shizuku). Android keeps a limited number of records per app.
- Interpretation used by the engine:
  - many memory kills, especially at importance ≤ 230 (foreground/visible/perceptible) → RAM shortage;
  - crashes in one app → that app (update, clear cache, reinstall);
  - crashes across many unrelated apps → system cause: nearly full storage, outdated Android System
    WebView / Play services, corrupted caches; Safe mode to rule out a third-party app;
  - ANRs together with memory pressure or slow storage → those, not the app.
- **[DOC]** `/proc/vmstat` `allocstall_*` counts direct reclaim: an app had to wait while memory was freed.
  `/proc/pressure/memory` (PSI) gives the share of time tasks stalled on memory. Both are read via
  Shizuku if the app itself is blocked by SELinux.

## 1b. Why apps open slowly

1. **Not compiled.** After installing or updating an app, ART runs it with only `verify` until the
   background dexopt job compiles it with its profile (`speed-profile`). That job runs when the phone is
   idle and charging [DOC: AOSP ART Service]. On a phone that is rarely left idle on the charger, many
   apps stay uncompiled and start through the interpreter/JIT. The app reads each app's compiler filter
   (`dumpsys package dexopt`) and can start the job (`pm bg-dexopt-job`) through Shizuku.
2. **Killed in the background.** A cold start is several times slower than a warm/hot one. `am start -W`
   reports `LaunchState: COLD/WARM/HOT` [DOC: AOSP app startup], which the multitasking retention test
   uses to show whether the phone kept an app alive.
3. **Storage.** A nearly full flash device is slower to write (f2fs GC), and app start reads many files.
4. **Heat / CPU caps.** Measured by the sustained benchmark and frequency caps.

## 2. Samsung-specific behaviour

### Game Optimizing Service (GOS)
- **[VERIFIED]** In March 2022 Geekbench delisted Galaxy S10/S20/S21/S22 (later Tab S8) after showing GOS
  throttled thousands of listed apps but not benchmark apps (Geekbench / Android Authority / XDA / 9to5Google).
  Samsung said GOS only manages games and released an update adding a user option.
- **Relevance to the A23:** GOS ships on mid-range Galaxy phones too, but the controversy and tests were on
  flagships. Its effect is limited to apps on its list (mainly games).
- **Decision:** the app never disables GOS. It is also a thermal safeguard, and the brief rules out
  disabling thermal protection. Gamers are pointed to Game Booster ▸ game performance settings.

### RAM Plus (storage-backed virtual memory)
- **[DOC/REPORTED]** RAM Plus adds swap on internal storage. Android Authority found the toggle mainly
  changes the swap target and that zRAM always remains. SamMobile says turning RAM Plus off does not
  disable zRAM.
- **[REPORTED]** Results conflict. Some users see no launch-speed change but better app retention. Others
  report faster multitasking with it off. No controlled A23 benchmark was found.
- **Decision for a 4 GB phone:** keep it **on** by default. With 4 GB the extra swap is what keeps a few
  apps alive. The multitasking retention test is the A/B test: run it, change RAM Plus size, restart, run
  it again. Turning it off is only suggested when storage is nearly full.

### Device care, Sleeping/Deep sleeping apps, Adaptive battery
- **[DOC]** Background usage limits only reduce background work of selected apps. They do not slow the
  foreground app. Keeping them is reasonable. The app recommends deep sleep only for apps it measured
  running long background services while you barely use them.
- **[DOC]** Adaptive battery uses App Standby Buckets (AOSP). With Shizuku the app shows each app's bucket.

### Performance profiles / "Enhanced processing"
- Older One UI versions had an "Enhanced processing" toggle and newer flagships have a "Performance
  profile". Neither is confirmed for the A23 on One UI 6/7, so the app does not hard-code a recommendation.
  It measures CPU frequency caps directly instead (`scaling_max_freq` vs `cpuinfo_max_freq`).

### Deliberate slowdown claims
- **[REJECTED without evidence]** No source documents age-based CPU throttling on Samsung phones, unlike
  Apple's 2017 battery-based performance management. The app does not claim it exists. It measures caps
  and throttling and reports what it sees.

## 3. Android mechanisms that matter

| Mechanism | What happens on an old phone | Measurable from an app? |
|---|---|---|
| Low-memory killer (lmkd) + PSI | Cached apps killed → cold starts | `ActivityManager.MemoryInfo`, `/proc/meminfo`; PSI usually blocked; per-process via Shizuku `dumpsys meminfo` |
| zRAM / swap | Compression CPU cost on app switch | `SwapTotal/SwapFree`; `dumpsys meminfo` ZRAM line |
| Thermal HAL throttling | Lower clocks after minutes of load | `PowerManager.getCurrentThermalStatus`, `getThermalHeadroom` (API 30+, call ≤ once/10 s, NaN = unsupported) [DOC: Android ADPF Thermal API]; sensors via `dumpsys thermalservice` |
| CPU frequency caps | Power saving / thermal limits | cpufreq sysfs (often readable; Shizuku fallback) |
| f2fs near-full | GC and fragmentation raise write latency | free space; fsync-based random-write benchmark; `dumpsys diskstats` latency |
| ART compilation | Apps run JIT/interpreted until profile-guided dexopt runs (idle + charging) | `pm bg-dexopt-job` via Shizuku; AOSP documents `cmd package compile -m speed-profile` [DOC: AOSP ART JIT / ART Service] |
| Accessibility services | Every UI event is dispatched to them | `AccessibilityManager.getEnabledAccessibilityServiceList` |
| Animation scales | Fixed wait on every transition (perceived only) | `Settings.Global` |
| Launcher jank | Dropped frames on the home screen | `dumpsys gfxinfo <launcher>` via Shizuku |

## 4. Hardware ageing

- **Battery:** capacity fade and higher internal resistance are well established. Android 14 added
  `EXTRA_CYCLE_COUNT`, but Samsung users report One UI does not show cycle counts. Whether the A23
  firmware fills it in is **unknown**, so the app reads it and says "not reported" if empty. Capacity is
  estimated as charge counter ÷ state of charge and labelled an estimate (±5–10 %). Samsung Members
  diagnostics is the confirmation path.
- **Storage:** Android has no public flash-health API. The app tries Qualcomm UFS health descriptors
  through Shizuku and otherwise reports "not accessible". It never infers wear. What it measures is
  real-world write latency, which is what users feel.
- **Thermal:** paste/pad ageing cannot be measured directly. The sustained benchmark (performance and
  temperature over 3–15 min) shows whether heat is the limiting factor.

## 5. Interventions – evidence and decision

| Intervention | Changes | Benefit type | Evidence | Access | Reversible | Implemented as |
|---|---|---|---|---|---|---|
| Free storage to ≥15–20 % | f2fs free space, swap room | Measurable (write latency) | [DOC] Android low-storage thresholds, f2fs GC design | none | yes (backups) | guided, triggered < 15 % free |
| Remove cleaner/booster apps | stops forced kills | Measurable (fewer cold starts) | [DOC] Android memory management | none | yes | guided, name-pattern detection |
| Deep-sleep apps with long FGS time | less background CPU/RAM | Measurable | UsageStats FGS time on this phone | Usage Access | yes | guided per app |
| Disable unused partner/Samsung packages **only if measured resident/active** | frees that RAM/CPU | Measurable, usually small | per-package review + measurement | Shizuku | yes (`pm enable`) | allow-listed, logged |
| ART background dexopt | AOT-compiles apps | Measurable app start | [DOC] AOSP ART Service | Shizuku | n/a (harmless) | offered when used apps are `verify`/`quicken`, logged |
| Lighter app versions / web app for rarely used heavy apps | resident memory | Measurable (fewer kills) | per-app PSS from exit-info and meminfo | none | yes | guided in memory-kill finding |
| Update WebView / Play services, clear crashing app cache | removes crash causes | stability | [DOC] general Android troubleshooting | none | yes | guided in crash finding |
| Background process limit (developer options) | forces kills | **harmful** if changed | – | manual | yes | **rejected** as a tweak; the memory-kill finding asks you to check it is "Standard limit" when developer options are on (Android has no public API to read it) |
| Animation scales 0.5× | shorter transitions | **Perceived only** | trivially true | Shizuku / WRITE_SECURE_SETTINGS / manual | yes | logged with rollback |
| 120 Hz adaptive | smoother scrolling | **Perceived only**, costs battery | – | manual | yes | guided if running 60 Hz |
| Static wallpaper | less GPU work | small, measurable | – | manual | yes | guided if live wallpaper |
| Turn off "Don't keep activities" | stops activity destruction | large, measurable | [DOC] developer option | manual | yes | critical finding |
| Restart / weekly auto-restart | clears leaks/fragmentation | measurable via available RAM | [REPORTED] | manual | n/a | low, if uptime > 7 d |
| RAM Plus toggle | swap size | mixed | [REPORTED, conflicting] | manual | yes | **A/B experiment** |
| Battery replacement | capacity, voltage sag | endurance/thermal | [VERIFIED] general Li-ion ageing | service | – | if estimate < 80 % |
| Factory reset | – | – | not needed for any finding | – | – | **not recommended** |
| Root, custom kernels, undervolt/overclock, thermal mods | – | short-term burst | risky | root | often not | **rejected** |
| Disabling GOS / thermal services | removes thermal protection | burst only | – | – | – | **rejected** |
| Debloat lists from the internet | random packages | unknown | [REPORTED] side effects (e.g. broken Routines) | ADB | yes | **rejected**: only reviewed packages with measured cost |

## 6. Sources

- Samsung US spec sheet, Galaxy A23 5G: https://image-us.samsung.com/SamsungUS/support/policy/A23_5G_Spec_Sheet_021723.pdf
- GSMArena, Galaxy A23 5G: https://m.gsmarena.com/samsung_galaxy_a23_5g-11736.php
- Samsung Ireland product page (5000 mAh): https://www.samsung.com/ie/business/smartphones/galaxy-a/galaxy-a23-5g-orange-64gb-sm-a236bzoueub/
- Samsung Saudi page (RAM variants): https://www.samsung.com/sa_en/business/smartphones/galaxy-a/galaxy-a236-sm-a236ezkumea/
- Kimovil (SM-A236B 4/6 GB, 64/128 GB): https://www.kimovil.com/en/where-to-buy-samsung-galaxy-a23
- Samsung One UI 7 upgrade (eligible devices): https://www.samsung.com/latin_en/support/mobile-devices/one-ui-7-upgrade-with-android-15/
- SamLover, One UI 7 for A23 5G in the US: https://samlover.com/2025/07/04/galaxy-a23-gets-one-ui-7-in-the-us/amp/
- Samsung Community, foreground apps killed on 4 GB devices (anecdotal): https://r2.community.samsung.com/t5/Galaxy-A/Foreground-apps-being-killed-on-one-ui-8-on-4gb-ram-devices/td-p/21977351
- Samsung Community, A23 5G UI lag (anecdotal): https://r2.community.samsung.com/t5/Galaxy-A/I-just-brought-a-samsung-galaxy-a23-5g-and-the-UI-lags-not/td-p/14253296
- Samsung support, slow or unresponsive device: https://www.samsung.com/us/support/troubleshoot/TSG10013246/
- ApplicationExitInfo (REASON_LOW_MEMORY, isLowMemoryKillReportSupported): https://developer.android.com/reference/android/app/ApplicationExitInfo
- Low-memory kills (Android vitals): https://developer.android.com/games/optimize/vitals/lmk
- Geekbench/GOS: https://www.androidauthority.com/geekbench-delists-samsung-flagships-3129230/ , https://9to5google.com/2022/03/07/samsung-galaxy-results-geekbench-removed/
- RAM Plus: https://www.androidauthority.com/phone-out-of-ram-3565667/ , https://www.sammobile.com/news/samsung-ram-plus-does-not-work-the-way-you-think/
- Android Thermal API: https://developer.android.com/games/optimize/adpf/thermal
- BatteryManager (EXTRA_CYCLE_COUNT): https://developer.android.com/reference/android/os/BatteryManager
- AOSP ART JIT compiler / ART Service: https://source.android.com/docs/core/runtime/jit-compiler , https://source.android.com/docs/core/runtime/configure/art-service
- Shizuku API (UserService): https://github.com/RikkaApps/Shizuku-API
- UAD-ng (debloat tool; used only as a reference for package purposes): https://github.com/Universal-Debloater-Alliance/universal-android-debloater-next-generation/wiki
