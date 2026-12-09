# Testing – Perf Lab 2

`./gradlew testA52sDebugUnitTest testA23DebugUnitTest` – 51 tests per flavor:
- DeepTest: batterystats checkin parsing (per-state CPU, wakelocks, alarms), mount / freezer / f2fs / flash /
  cooling / ps parsers, battery resistance math.
- EngineTest: verdict grouping, headline without Shizuku, security finding by patch level, plus v1 rules.
- ParsersTest, BenchTest: v1 parsers and benchmark helpers; device catalogue for both phones.
- ProgressTest: step lifecycle (to do → done → confirmed), no false "fixed" without Shizuku, regressions, before/after proof with noise threshold.
- SmokeTest (Robolectric): every tab renders.

`./gradlew lintA52sRelease lintA23Release` – 0 errors.

Not done: running on real hardware. Samsung firmware output formats are therefore unverified; parsers
return null rather than guessing, and findings fall back to "not determined".
