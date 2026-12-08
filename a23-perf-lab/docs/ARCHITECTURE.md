# Architecture and capability matrix

## Access levels

| Level | How you get it | What it unlocks in this app |
|---|---|---|
| **Ordinary app** | install | device/firmware info, RAM totals, `/proc/meminfo` (swap), CPU frequency files (if SELinux allows), battery sticky intent + BatteryManager, thermal status/headroom, storage totals, display modes, animation scales, accessibility services, live wallpaper, battery-optimisation exemptions, boot receivers, all benchmarks except app-launch |
| **Usage Access** (special access) | Settings ▸ Apps ▸ Special access ▸ Usage data access | per-app last use, foreground time, **foreground-service time** (best background-activity signal available to apps), FGS start events, per-app app/data/cache size |
| **Shizuku** (ADB shell, uid 2000) | Shizuku app + Wireless debugging | `dumpsys meminfo` (per-process memory, zRAM), `dumpsys cpuinfo` (per-process CPU), `dumpsys thermalservice` (all sensors, throttling), `dumpsys gfxinfo` (launcher jank), `dumpsys diskstats` (write latency), standby buckets, Samsung `dumpsys battery` fields, Samsung settings (`refresh_rate_mode`, adaptive battery), `am start -W` cold-start timing; actions: animation scales, `pm disable-user` (allow-list), `pm bg-dexopt-job`, `pm trim-caches` |
| **WRITE_SECURE_SETTINGS** (one-time `adb shell pm grant`) | ADB from a PC | animation-scale changes without Shizuku |
| **Root** | not required, not used | — |
| **Impossible for any non-system app** | — | flash wear on Samsung (blocked sysfs), other apps' wakelock statistics without root (`dumpsys batterystats` is only partly readable), kernel scheduler tuning, CPU governor changes, thermal-limit changes (deliberately out of scope) |

## Modules

```
diag/      Collector (unprivileged), PrivilegedProbe (Shizuku, read-only), Parsers (pure, unit-tested), DeviceCatalog
bench/     Benchmark (CPU, memory, storage, UI frames, sustained, app launch), Stats/BenchCompare
engine/    Engine (rules → Recommendation), KnownPackages (reviewed allow-list)
privileged/ Privileged (Shizuku binding), ShellUserService (binder run in the Shizuku process)
data/      Store (JSON files), Actions (apply + log + rollback)
report/    ReportBuilder (Markdown)
ui/        Compose screens: Overview, Diagnostics, CPU & RAM, Storage, Apps, Optimise, Benchmark, Reports
```

## Design rules

1. **Measure first.** Each recommendation is created by a rule that cites the measurements that fired it.
2. **Label every number:** measured / reported by OS / estimate / not accessible.
3. **Perceived vs computational:** animation and refresh-rate items are tagged "perceived responsiveness only".
4. **Logged, reversible changes.** `Actions` writes the change-log entry *before* executing, stores the
   previous value, and offers a one-tap rollback. Only allow-listed settings keys and allow-listed packages
   can be changed, and this is enforced in `Actions` as well as in the UI.
5. **Nothing destructive by default.** No personal files are touched. Cache clearing needs explicit
   confirmation. App data is never cleared.
6. **Lightweight.** No background services, no wake locks, no scheduled jobs, no INTERNET permission. The
   app only does work while it is open. Release APK ≈ 2.3 MB.

## Benchmark methodology

- CPU: fixed integer/FP/sort work units; 1 s warm-up; 3 × 3 s single-thread and 3 × 4 s all-core runs;
  median and coefficient of variation (CV) reported.
- Memory: 32 MB `arraycopy` bandwidth (GB/s); random pointer chase over a Sattolo cycle (ns/access).
- Storage: 256 MB sequential write with fsync; 600 × 4 KB random writes each followed by `fdatasync`
  (IOPS, p99 latency: the pattern SQLite uses); sequential read via O_DIRECT with buffer-alignment probing.
  Reads faster than 1.5 GB/s are marked **invalid** (page-cache hit), because f2fs+fscrypt on older kernels
  can silently ignore O_DIRECT.
- UI: Choreographer frame intervals for 6 s while an animation runs; p95 and missed-frame % (> 1.5 × vsync).
- Sustained: all-core load in 10 s windows for 3–15 min with battery temperature, thermal status and headroom
  recorded; result = last-minute mean ÷ first window.
- App launch (Shizuku): `am start -W -S` × 3 per app, median.
- Comparison: a change counts only if it exceeds max(5 %, 2 × CV); invalid metrics are excluded.
- Conditions are recorded (charging, temperature, power saving, thermal status) and warnings are shown
  when they make runs non-comparable.
