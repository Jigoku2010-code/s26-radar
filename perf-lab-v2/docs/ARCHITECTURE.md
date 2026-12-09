# Architecture – Perf Lab 2

One Gradle project, namespace `dev.perflab`, two product flavors (`a52s`, `a23`). Each flavor has its own
applicationId, app name, `BuildConfig.TARGET_PHONE` and signing key from `keystore.properties`.

```
diag/      Collector (unprivileged facts), DeepProbe + DeepParsers (Shizuku: batterystats -c, mount,
           activity settings, f2fs sysfs, flash health, cooling devices, ps, props, SurfaceFlinger, zram)
engine/    VerdictEngine: turns Facts + benchmarks + system_server samples into Findings grouped as
           Fixable / Repair / Permanent / Not a cause / Unknown, plus the background audit.
           Features: package -> plain-language feature map. Engine (v1 rule list) still powers "All findings".
bench/     Benchmarks incl. battery-limiter test (BatteryMath).
data/      Store (prefs, history, sys samples), Actions (whitelisted, confirmed, reversible shell actions).
ui/        Verdict, Plan, Background screens (VerdictScreens.kt) + the v1 screens.
report/    Markdown/JSON export including the verdict and plan.
```

Privileged commands run in Shizuku's UserService (`ShellUserService`) with shell uid. Every write action
records a rollback in the change history.
