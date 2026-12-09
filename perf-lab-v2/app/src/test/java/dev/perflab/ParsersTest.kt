package dev.perflab

import dev.perflab.diag.DeviceCatalog
import dev.perflab.diag.Parsers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sample outputs are trimmed copies of the formats produced by Android 13/14 (AOSP dumpsys implementations). */
class ParsersTest {
    @Test fun meminfo() {
        val m = Parsers.meminfo("MemTotal:        5652872 kB\nMemFree:          172340 kB\nMemAvailable:    1840332 kB\nSwapTotal:       4194300 kB\nSwapFree:        2200000 kB\n")
        assertEquals(5652872L, m["MemTotal"]); assertEquals(4194300L, m["SwapTotal"]); assertEquals(2200000L, m["SwapFree"])
    }

    @Test fun psi() {
        val p = Parsers.psi("some avg10=1.50 avg60=3.25 avg300=2.00 total=123456\nfull avg10=0.10 avg60=0.20 avg300=0.30 total=999\n")!!
        assertEquals(3.25, p.someAvg60, 1e-9); assertEquals(0.20, p.fullAvg60!!, 1e-9)
        assertNull(Parsers.psi("garbage"))
    }

    @Test fun cpuParts() {
        val parts = Parsers.cpuParts("processor\t: 0\nCPU part\t: 0xd05\nprocessor\t: 7\nCPU part\t: 0xd41\n")
        assertEquals(listOf("Cortex-A55", "Cortex-A78"), parts)
    }

    private val dumpsysMeminfo = """
Applications Memory Usage (in Kilobytes):
Uptime: 123 Realtime: 456

Total PSS by process:
    412,345K: com.sec.android.app.launcher (pid 2345 / activities)
    201,000K: system (pid 1100)
     55,123K: com.facebook.services (pid 7777)

Total PSS by OOM adjustment:
    999K: Native

Total RAM: 5,652,872K (status normal)
 Free RAM: 1,840,332K (  220,000K cached pss + 1,500,000K cached kernel +   120,332K free)
 Used RAM: 3,500,000K (3,000,000K used pss +   500,000K kernel)
 Lost RAM:   312,540K
     ZRAM:   600,000K physical used for 1,900,000K in swap (4,194,300K total swap)
""".trimIndent()

    @Test fun meminfoProcesses() {
        val p = Parsers.meminfoProcesses(dumpsysMeminfo)
        assertEquals(3, p.size)
        assertEquals("com.sec.android.app.launcher", p[0].name); assertEquals(412345L, p[0].pssKb); assertEquals(2345, p[0].pid)
        assertEquals("system", p[1].name)
    }

    @Test fun meminfoRssHeaderAndroid14() {
        val p = Parsers.meminfoProcesses("Total RSS by process:\n    300,000K: com.example (pid 1 / activities)\n\n")
        assertEquals(1, p.size); assertEquals(300000L, p[0].pssKb)
    }

    @Test fun meminfoSummary() {
        val s = Parsers.meminfoSummary(dumpsysMeminfo)
        assertEquals(5652872L, s.totalRamKb); assertEquals(1840332L, s.freeRamKb); assertEquals(312540L, s.lostRamKb)
        assertEquals(600000L, s.zramPhysicalKb); assertEquals(1900000L, s.swapUsedKb); assertEquals(4194300L, s.swapTotalKb)
    }

    @Test fun cpuinfo() {
        val c = Parsers.cpuinfo("""
Load: 6.12 / 5.98 / 5.80
CPU usage from 61234ms to 1234ms ago (2024-01-01 10:00:00.000 to 2024-01-01 10:01:00.000):
  12% 1100/system_server: 8% user + 4% kernel / faults: 100 minor
  3.5% 7777/com.facebook.services: 2% user + 1.5% kernel
  20% 2345/com.sec.android.app.launcher: 15% user + 5% kernel
40% TOTAL: 25% user + 12% kernel + 1% iowait
""".trimIndent())
        assertEquals(6.12, c.load1!!, 1e-9)
        assertEquals("com.sec.android.app.launcher", c.processes.first().name)
        assertEquals(3, c.processes.size); assertEquals(40.0, c.totalPercent!!, 1e-9)
    }

    @Test fun thermal() {
        val t = Parsers.thermalservice("""
IsStatusOverride: false
ThermalEventListeners:
Thermal Status: 1
Cached temperatures:
	Temperature{mValue=99.0, mType=0, mName=OLD, mStatus=0}
HAL Ready: true
Current temperatures from HAL:
	Temperature{mValue=36.5, mType=2, mName=battery, mStatus=0}
	Temperature{mValue=48.2, mType=0, mName=cpu-1-0-usr, mStatus=1}
Current cooling devices from HAL:
	CoolingDevice{mValue=0, mType=2, mName=cpu0}
""".trimIndent())
        assertEquals(1, t.status); assertEquals(2, t.sensors.size)
        assertEquals("cpu-1-0-usr", t.sensors[1].name); assertEquals(1, t.sensors[1].status)
    }

    @Test fun gfxinfo() {
        val g = Parsers.gfxinfo("""
Stats since: 123ns
Total frames rendered: 1200
Janky frames: 180 (15.00%)
50th percentile: 8ms
90th percentile: 17ms
95th percentile: 25ms
99th percentile: 48ms
""".trimIndent())!!
        assertEquals(1200L, g.totalFrames); assertEquals(15.0, g.jankyPercent, 1e-9); assertEquals(48, g.p99)
        assertNull(Parsers.gfxinfo("No process found"))
    }

    @Test fun misc() {
        assertEquals(3, Parsers.diskstatsLatencyMs("Latency: 3ms [512B Data Write]\nData-Free: 1K / 2K total"))
        assertEquals(412, Parsers.amStartTotalTime("Status: ok\nLaunchState: COLD\nActivity: x\nTotalTime: 412\nWaitTime: 420\nComplete"))
        assertEquals(mapOf("com.a" to 10, "com.b" to 45), Parsers.standbyBuckets("com.a: 10\ncom.b: 45\nnoise line"))
        assertEquals("restricted", Parsers.bucketName(45))
        assertEquals("f2fs (rw,lazytime,seclabel,nosuid,nodev,noatime)", Parsers.dataFilesystem("/dev/block/dm-9 /data f2fs rw,lazytime,seclabel,nosuid,nodev,noatime,background_gc=on 0 0"))
        assertEquals("6.1.1", Parsers.oneUiVersion("60101")); assertEquals("6.1", Parsers.oneUiVersion("60100")); assertNull(Parsers.oneUiVersion(null))
        val bat = Parsers.samsungBatteryFields("Current Battery Service state:\n  level: 80\n  mSavedBatteryAsoc: 87\n  mSavedBatteryUsage: 54321\n")
        assertEquals("87", bat["mSavedBatteryAsoc"]); assertTrue("level" !in bat)
    }

    @Test fun catalogue() {
        val v = DeviceCatalog.identify("SM-A236B")
        assertNotNull(v); assertEquals("Galaxy A23 5G", v!!.marketingName); assertEquals(5000, v.designCapacityMah)
        assertEquals("Galaxy A23 5G", DeviceCatalog.identify("SM-A236U1")!!.marketingName)
        assertEquals("Galaxy A23 5G (Japan)", DeviceCatalog.identify("SC-56C")!!.marketingName)
        assertEquals("Galaxy A23 (4G)", DeviceCatalog.identify("SM-A235F")!!.marketingName)
        assertEquals("Galaxy A52s 5G", DeviceCatalog.identify("SM-A528B")!!.marketingName); assertNull(DeviceCatalog.identify("SM-S911B"))
        assertEquals(4, DeviceCatalog.ramTierGb(3_678_000L * 1024)) // typical 4 GB A23 5G
        assertEquals(6, DeviceCatalog.ramTierGb(5_652_872L * 1024))
        assertEquals(8, DeviceCatalog.ramTierGb(7_600_000L * 1024))
    }

    @Test fun exitInfoRecords() {
        val dump = """
ACTIVITY MANAGER PROCESS EXIT INFO (dumpsys activity exit-info)
  package: com.whatsapp
    Historical Process Exit for uid=10234
        ApplicationExitInfo #0:
          timestamp=2026-12-07 21:14:03.123 pid=12345 realUid=10234 packageUid=10234 definingUid=10234 user=0
          process=com.whatsapp reason=3 (LOW_MEMORY) subreason=0 (UNKNOWN) status=0
          importance=100 pss=212MB rss=310MB description=null state=empty trace=null
        ApplicationExitInfo #1:
          timestamp=2026-12-07 20:01:00.000 pid=1111 realUid=10234 packageUid=10234 definingUid=10234 user=0
          process=com.whatsapp:pushservice reason=2 (SIGNALED) subreason=0 (UNKNOWN) status=9
          importance=400 pss=40MB rss=80MB description=null state=empty trace=null
  package: com.example.game
    Historical Process Exit for uid=10300
        ApplicationExitInfo #0:
          timestamp=2026-12-06 10:00:00.000 pid=2222 realUid=10300 packageUid=10300 definingUid=10300 user=0
          process=com.example.game reason=5 (CRASH_NATIVE) subreason=0 (UNKNOWN) status=0
          importance=100 pss=500MB rss=600MB description=null state=empty trace=null
        ApplicationExitInfo #1:
          timestamp=2026-12-06 09:00:00.000 pid=2221 realUid=10300 packageUid=10300 definingUid=10300 user=0
          process=com.example.game reason=6 (ANR) subreason=0 (UNKNOWN) status=0
          importance=100 pss=480MB rss=590MB description=null state=empty trace=null
"""
        val r = Parsers.exitInfo(dump)
        assertEquals(4, r.size)
        val first = r[0]
        assertEquals("com.whatsapp", first.pkg); assertTrue(first.isMemoryKill); assertTrue(first.userVisible); assertEquals(212L * 1024, first.pssKb)
        assertNotNull(first.timestamp)
        assertFalse(r[1].isMemoryKill); assertTrue(r[1].possibleMemoryKill); assertTrue(r[1].memKill(false)); assertFalse(r[1].memKill(true)); assertFalse(r[1].userVisible); assertEquals("com.whatsapp:pushservice", r[1].process)
        assertTrue(r[2].isCrash && r[2].pkg == "com.example.game"); assertTrue(r[3].isAnr)
        assertTrue(Parsers.exitInfo("garbage\nno records").isEmpty())
    }

    @Test fun vmstatDexoptAndLaunchState() {
        val vm = Parsers.vmstat("nr_free_pages 12345\nallocstall_normal 40\nallocstall_movable 60\npswpin 777\nbad line here")
        assertEquals(100L, Parsers.allocStalls(vm)); assertEquals(777L, vm["pswpin"])
        val dex = Parsers.dexoptStatus("""
Dexopt state:
  [com.whatsapp]
    path: /data/app/~~a/com.whatsapp-b/base.apk
      arm64: [status=speed-profile] [reason=bg-dexopt] [primary-abi]
  [com.instagram.android]
    path: /data/app/~~c/com.instagram.android-d/base.apk
      arm64: [status=verify] [reason=install] [primary-abi]
""")
        assertEquals("speed-profile", dex["com.whatsapp"]); assertEquals("verify", dex["com.instagram.android"])
        assertFalse(Parsers.isUncompiled(dex["com.whatsapp"]!!)); assertTrue(Parsers.isUncompiled(dex["com.instagram.android"]!!))
        assertEquals("COLD", Parsers.amLaunchState("Starting: Intent { }\nStatus: ok\nLaunchState: COLD\nActivity: x/.Main\nTotalTime: 1234\nWaitTime: 1250"))
        assertNull(Parsers.amLaunchState("Status: ok"))
    }
}
