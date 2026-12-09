# Research notes – v2: why a Galaxy A52s / A23 gets slower, and what can be done

Method: every claim that drives a finding in the app was checked against a primary source (AOSP source,
kernel documentation, peer-reviewed papers, NVD) rather than vendor marketing or tips sites. Samsung
statements are labelled as such and are only used where they were confirmed some other way.

Labels: **[SOURCE]** AOSP or kernel code and docs · **[PAPER]** peer-reviewed or academic · **[VENDOR]**
Samsung/Google statement · **[REPORTED]** press or forum reports · **[REJECTED]** popular claim without
support.

## 1. Causes the app can measure and fix

### 1.1 Storage maintenance never runs (f2fs fragmentation, no TRIM)
- vold's `IdleMaint` runs `fstrim` and f2fs garbage collection only when the device is **idle and charging**,
  scheduled by the system at night. **[SOURCE]** AOSP `system/vold/IdleMaint.cpp`; `dumpsys mount` prints
  "Last maintenance". A 1970 date means it has never run.
- Kim et al., *USENIX FAST '26*, measured file-system state on about 10,000 Android phones. About 30 % were
  severely fragmented (>70 % dirty segments). Fill level correlated with fragmentation at 0.74, and
  worst-case write latency reached about 2 s/MB. **[PAPER]**
  ([pdf](https://www.usenix.org/system/files/fast26-kim-jungae.pdf))
- Ji et al., *HotStorage '16*: on aged phones, fragmentation measurably slows app I/O. **[PAPER]**
  ([pdf](https://www.usenix.org/system/files/conference/hotstorage16/hotstorage16_ji.pdf))
- The segment counters are documented in [sysfs-fs-f2fs](https://www.kernel.org/doc/Documentation/ABI/testing/sysfs-fs-f2fs). **[SOURCE]**
- **App action:** read the last maintenance date and dirty/free segments, and run `sm idle-maint run` (Android's
  own job) on request.

### 1.2 Apps run uncompiled after updates
- ART compiles apps from profiles in the background-dexopt job, which also needs idle + charging. After an OTA,
  apps fall back to `verify` and run through the interpreter/JIT. **[SOURCE]**
  [ART Service](https://source.android.com/docs/core/runtime/configure/art-service),
  [JIT](https://source.android.com/docs/core/runtime/jit-compiler)
- **App action:** list frequently used apps that aren't compiled, and run `pm bg-dexopt-job` on request.

### 1.3 System processes grow with uptime (software aging)
- Cotroneo, Fucci, Natella et al. (*ISSRE 2016*; *Empirical Software Engineering* 2020) ran long experiments on
  Android. Response time got worse with uptime, and this correlated with memory growth and GC activity of
  system_server and other core processes. A restart brought it back. **[PAPER]**
- **App action:** store system_server RSS after each restart as *your* baseline, compare it with now, and
  suggest the One UI weekly auto-restart.

### 1.4 Background work you don't use
- BatteryStats' checkin output gives per-uid CPU time **by process state** (top, foreground service,
  background, cached…), plus wakelocks, alarms (wake-ups), jobs and syncs. **[SOURCE]** AOSP 14
  `BatteryStats.dumpCheckinLocked` (checkin version 9).
- The app adds up CPU time outside the "top" state, per day since the last full charge, and compares it with
  foreground use. About 50 Samsung, Google and carrier packages are mapped to plain-language feature names and
  "how to turn off / what you lose". Package roles were cross-checked with the
  [UAD-ng wiki](https://github.com/Universal-Debloater-Alliance/universal-android-debloater-next-generation/wiki)
  and [bayton sysapps](https://sysapps.bayton.org/packages/com.samsung.android.rubin.app). Critical packages
  (Find My Mobile, Device care, GOS, Play services) are marked *keep*.

### 1.5 "Does uninstalling apps help?" **[REJECTED as a general claim]**
- No peer-reviewed or controlled study shows that an installed but **idle** app slows Android. A package that
  doesn't run costs storage and a small amount of package-manager metadata. The costs that matter are CPU time,
  wake-ups and resident memory, and all of them need the app to **run**. **[SOURCE]** process lifecycle and
  LMK docs.
- That is why the app measures which apps ran rather than advising "uninstall what you don't use". The idle-app
  count is shown explicitly so you can see that removing them won't help speed.

### 1.6 Cached-app freezer
- Android 11+ `CachedAppOptimizer` freezes cached processes (cgroup freezer) so they use no CPU. It is
  controlled by the global setting `cached_apps_freezer`, and the state is visible as `use_freezer=` in
  `dumpsys activity settings`. **[SOURCE]** Samsung's default varies between firmwares **[REPORTED]**, so the
  app reads it rather than assuming.

### 1.7 Developer-option leftovers
- Animation scale 0 or >1, "Don't keep activities", a background-process limit, forced MSAA, GPU debugging and
  debug system props make Android slower or kill apps more often. This is by definition: they are
  developer-only knobs. **[SOURCE]** The app lists each one it finds with a one-tap reset.

### 1.8 RAM Plus (virtual memory)
- RAM Plus is swap to flash on top of zram. SamMobile and Android Police tested it: it raises how many apps stay
  cached, but swapped pages are slower to bring back than a cold start in some cases.
  **[REPORTED]** ([SamMobile](https://www.sammobile.com/news/samsung-ram-plus-does-not-work-the-way-you-think/),
  [Android Police](https://www.androidpolice.com/samsung-ram-plus-phone-how-to-disable/)). The app reads the
  setting and zram stats and only suggests changing it when kills/launch data point that way. It is presented
  as an A/B test, not a rule.

## 2. Hardware aging

### 2.1 Battery – the main hardware cause of slowdown
- Li-ion internal resistance rises with cycling and is higher at low charge and low temperature.
  **[PAPER]** ([Politecnico di Milano](https://re.public.polimi.it/bitstream/11311/1227399/5/Aging%20effect%20on%20the%20variation%20of%20Li-ion%20battery%20resistance%20as%20function%20of%20temperature%20and%20state%20of%20charge_post_print.pdf))
- Qualcomm's **BCL** (battery current limiter) and LMh throttle the CPU when voltage drops below thresholds.
  **[SOURCE]** ([bcl.txt](https://android.googlesource.com/kernel/msm.git/+/android-msm-bullhead-3.10-n-preview-1/Documentation/devicetree/bindings/arm/msm/bcl.txt))
  So a worn battery causes *CPU* slowdown, worst at low charge.
- **App test:** CPU speed at high vs low charge, internal resistance from the V/I step, and active
  vbat/ibat/bcl cooling devices. If the phone is slower at low charge and limiters engage, the finding is
  "Repair: battery replacement". Otherwise the battery is listed as *not a cause*.

### 2.2 Flash wear
- UFS/eMMC report a JEDEC life estimate (1 = 0–10 % used … 11 = exceeded) and a pre-EOL state. **[SOURCE]** Wear
  is permanent, but phone flash rarely gets near the level where it slows down in 3–5 years. The app reports
  which range it is in, if Samsung's SELinux lets the shell read it.

### 2.3 The chip itself
- Transistor aging (NBTI/BTI) slows circuits by a few percent over years. SoCs are designed with guard-bands so
  clocks stay the same. **[PAPER]** (BTI literature, for example IEEE TDMR surveys) The app lists this as *not
  a cause* and points to throttling or battery limiting instead, which it measures.

## 3. Permanent software changes

- **OS growth:** A52s launched on Android 11 and ended on 14 / One UI 6.1. A23 5G launched on Android 12 and ends
  on 15 / One UI 7. Each major version adds resident system services. On 4 GB (A23) this directly reduces the
  number of apps that stay in memory. Samsung's anti-rollback (bootloader fuse) blocks official downgrades.
  **[VENDOR + SOURCE]** The app compares `ro.product.first_api_level` with the current release.
- **End of support:** A52s security support ended in October 2025
  ([Samsung Community](https://eu.community.samsung.com/t5/mobile-apps-services/security-support-has-ended-for-galaxy-a03s-galaxy-a52s-galaxy/td-p/13445598)).
  A23 5G software support was reported ended in 2026
  ([SamMobile](https://sammobile.com/news/samsung-ends-software-update-support-galaxy-a23-5g)). **[REPORTED]**
  The app reads the actual patch level.
- **CVE-2026-0073:** an authentication bypass in wireless ADB, fixed in the 2026-05-01 patch.
  **[SOURCE]** [NVD](https://nvd.nist.gov/vuln/detail/cve-2026-0073). On patch levels before that, start Shizuku
  over USB and keep Wireless debugging off.

## 4. Samsung claims checked

| Claim | Verdict |
|---|---|
| "Uninstall unused apps to speed up your phone" (Samsung support) | Not supported for idle apps. Only apps that run cost anything (§1.5). |
| "Device care ▸ Optimise now" fixes slowdown | It closes background apps and clears caches, which is mostly temporary. It does **not** run storage maintenance or compile apps (§1.1, §1.2). |
| RAM Plus "adds RAM" | It's swap to flash. Whether it helps depends on your usage (§1.8). |
| Benchmark results represent everyday speed | Samsung's GOS throttled apps by name, and Geekbench delisted Galaxy flagships in 2022 ([9to5Google](https://9to5google.com/2022/03/07/samsung-galaxy-results-geekbench-removed/)). The app's benchmark doesn't rely on a whitelisted package name. |

## 5. What is not verified
- No run on a real A52s or A23. Samsung's dumpsys formats and SELinux policy may differ from AOSP. Unknown
  formats produce "not determined", not guesses.
- The battery test's thresholds come from the mechanism, not from a calibration on these exact phones.
- The DUMP-permission fallback without Shizuku is not implemented.

## 6. Where each button goes (verified)

Every button that opens a screen uses an action documented in the Android SDK reference
([android.provider.Settings](https://developer.android.com/reference/android/provider/Settings)), checked against
the API 34 sources:

| Button | Action |
|---|---|
| Open Settings | `ACTION_SETTINGS` |
| Open Developer options | `ACTION_APPLICATION_DEVELOPMENT_SETTINGS` |
| Open Storage | `ACTION_INTERNAL_STORAGE_SETTINGS` |
| Open Power saving | `ACTION_BATTERY_SAVER_SETTINGS` |
| Open App info | `ACTION_APPLICATION_DETAILS_SETTINGS` with `package:<that app>` |

Samsung menu paths written in the steps:
- **Auto restart:** Settings ▸ Battery and device care ▸ ⋮ ▸ Automation ▸ Auto restart at set times. Some
  One UI versions call it "Auto optimisation". [Samsung support](https://www.samsung.com/latin_en/support/mobile-devices/restart-your-galaxy-phone-regularly-to-prevent-it-from-slowing-down-or-freezing/)
- **Disable an app:** Settings ▸ Apps ▸ the app ▸ Disable. [Samsung support](https://www.samsung.com/in/support/mobile-devices/how-to-remove-or-disable-embedded-apps/)
- **Restrict an app:** Settings ▸ Apps ▸ the app ▸ Battery ▸ Restricted. This is the AOSP background restriction
  (app-op `RUN_ANY_IN_BACKGROUND`, see
  [ActivityManager.isBackgroundRestricted](https://developer.android.com/reference/android/app/ActivityManager#isBackgroundRestricted())).
  The app's Restrict button sets the same app-op through Shizuku and verifies it; Undo sets it back to `allow`.
  The Settings label is from the Samsung community, not an official page.
