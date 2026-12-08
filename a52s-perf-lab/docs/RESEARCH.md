# Research notes – Galaxy A52s 5G performance

Scope: why a 4–5-year-old Galaxy A52s 5G (SM-A528B) feels slower, which causes are measurable from an
app, and which interventions have real evidence. Evidence labels used below:

- **[DOC]** official documentation (AOSP / Android Developers / Samsung)
- **[VERIFIED]** independently reproduced or multiply reported with data
- **[REPORTED]** user/forum reports without controlled measurements
- **[HYPOTHESIS]** plausible, to be tested with this app's A/B benchmark
- **[REJECTED]** popular but unsupported or harmful

Limitation of this research: it was done from a build container. XDA and Reddit were not reachable, so
XDA-specific A52s threads could not be read first-hand; where community claims are mentioned they come
from Samsung Community posts and press coverage.

## 1. The device (do not assume – the app reads it)

| Item | Galaxy A52s 5G | Source |
|---|---|---|
| Model | SM-A528B (SM-A528N in Korea) | GSMArena, Samsung press [DOC] |
| SoC | Snapdragon 778G (SM7325, 6 nm) | Samsung UK press release, GSMArena [DOC] |
| CPU | 1× A78 2.4 GHz + 3× A78 2.2 GHz + 4× A55 1.9 GHz | Qualcomm spec [DOC] |
| GPU | Adreno 642L | GSMArena |
| RAM | 6 GB or 8 GB LPDDR4X (Europe mostly 6 GB) | GSMArena pre-launch report |
| Storage | 128/256 GB UFS (spec sheets disagree between UFS 2.1 and 2.2) | GSMArena / 91mobiles |
| Battery | 4500 mAh, 25 W | Samsung |
| Display | 6.5" Super AMOLED, 120 Hz | Samsung |
| Software | Launched Android 11 / One UI 3.1; Android 14 / One UI 6.x was the last major update | Beebom (One UI 6.0 rollout Dec 2023); final 6.1 status not confirmed by an official source |

Because spec sheets disagree (UFS 2.1 vs 2.2, final One UI 6.0 vs 6.1) the app reads model, Android
version, `ro.build.version.oneui`, RAM and storage from the phone instead of hard-coding them. The A52
(4G, SD720G) and A52 5G (SD750G) are separate models with different chips; the app identifies them by
model prefix (SM-A525 / SM-A526 / SM-A528).

## 2. Samsung-specific behaviour

### Game Optimizing Service (GOS)
- **[VERIFIED]** In March 2022 Geekbench delisted Galaxy S10/S20/S21/S22 (later Tab S8) after showing GOS
  throttled thousands of listed apps but not benchmark apps (Geekbench / Android Authority / XDA / 9to5Google).
  Samsung said GOS only manages games and released an update adding a user option.
- **Relevance to the A52s:** GOS ships on mid-range Galaxy phones too, but the controversy and tests were on
  flagships. Its effect is limited to apps on its list (mainly games).
- **Decision:** the app never disables GOS. It is also a thermal safeguard, and the brief rules out
  disabling thermal protection. Gamers are pointed to Game Booster ▸ game performance settings.

### RAM Plus (storage-backed virtual memory)
- **[DOC/REPORTED]** RAM Plus adds swap on internal storage. Android Authority found the toggle mainly
  changes the swap target and that zRAM always remains. SamMobile says turning RAM Plus off does not
  disable zRAM.
- **[REPORTED]** Results conflict. Some users see no launch-speed change but better app retention. Others
  report faster multitasking with it off. A Samsung support reply discouraged it. No controlled A52s
  benchmark was found.
- **Decision:** no blanket verdict. The app shows swap/zRAM usage and memory pressure, then offers an A/B
  experiment: baseline, toggle, reboot, re-benchmark. On a 6 GB phone RAM Plus is more likely to help
  app retention. Turning it off mainly helps when storage is nearly full or slow.

### Device care, Sleeping/Deep sleeping apps, Adaptive battery
- **[DOC]** Background usage limits only reduce background work of selected apps. They do not slow the
  foreground app. Keeping them is reasonable. The app recommends deep sleep only for apps it measured
  running long background services while you barely use them.
- **[DOC]** Adaptive battery uses App Standby Buckets (AOSP). With Shizuku the app shows each app's bucket.

### Performance profiles / "Enhanced processing"
- Older One UI versions had an "Enhanced processing" toggle and newer flagships have a "Performance
  profile". Neither is confirmed for the A52s on One UI 6, so the app does not hard-code a recommendation.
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
  `EXTRA_CYCLE_COUNT`, but Samsung users report One UI does not show cycle counts. Whether the A52s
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
| ART background dexopt | AOT-compiles apps | Measurable app start | [DOC] AOSP ART Service | Shizuku | n/a (harmless) | one-shot, logged |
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

- Samsung UK press release, Galaxy A52s 5G: https://news.samsung.com/uk/the-samsung-galaxy-a52s-5g-provides-enriched-entertainment-at-excellent-value
- GSMArena specs / review: https://www.gsmarena.com/samsung_galaxy_a52s_5g-11039.php , https://www.gsmarena.com/samsung_galaxy_a52s_5g-review-2323p3.php
- Beebom (One UI 6.0 rollout): https://gadgets.beebom.com/mobile/samsung-galaxy-a52s-5g-8gb-128gb
- Geekbench/GOS: https://www.androidauthority.com/geekbench-delists-samsung-flagships-3129230/ , https://www.xda-developers.com/geekbench-samsung-benchmark-manipulation/ , https://9to5google.com/2022/03/07/samsung-galaxy-results-geekbench-removed/
- RAM Plus: https://www.androidauthority.com/phone-out-of-ram-3565667/ , https://www.sammobile.com/news/samsung-ram-plus-does-not-work-the-way-you-think/ , https://www.androidpolice.com/samsung-ram-plus-phone-how-to-disable/
- Android Thermal API: https://developer.android.com/games/optimize/adpf/thermal
- BatteryManager (EXTRA_CYCLE_COUNT): https://developer.android.com/reference/android/os/BatteryManager
- AOSP ART JIT compiler / ART Service: https://source.android.com/docs/core/runtime/jit-compiler , https://source.android.com/docs/core/runtime/configure/art-service
- Shizuku API (UserService): https://github.com/RikkaApps/Shizuku-API
- UAD-ng (debloat tool; used only as a reference for package purposes): https://github.com/Universal-Debloater-Alliance/universal-android-debloater-next-generation/wiki
- Samsung Community reports on A52s One UI 6.x lag (anecdotal): https://r2.community.samsung.com/t5/Galaxy-A/A52s-problem-probably-you-are-facing-too/m-p/16709328
- UL 3DMark A52s stability data (crowd-sourced): https://benchmarks.ul.com/hardware/phone/Samsung+Galaxy+A52s+5G+review
