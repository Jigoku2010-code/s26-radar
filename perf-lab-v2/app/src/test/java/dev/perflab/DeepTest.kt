package dev.perflab

import dev.perflab.bench.BatteryMath
import dev.perflab.diag.DeepParsers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeepTest {
    // Lines in the exact layout of BatteryStats.dumpCheckinLocked (AOSP android-14), checkin version 9.
    private val checkin = """
9,0,i,vers,36,214,UP1A.231005.007,UP1A.231005.007
9,0,i,uid,10123,com.facebook.katana
9,0,i,uid,10200,com.whatsapp
9,0,i,uid,1000,android
9,0,i,uid,1000,com.android.settings
9,0,l,bt,0,36000000,30000000,36000000,30000000,1733700000000,28800000,25000000,4500,4100000,4300000,1000
9,0,l,dc,30,32,10,20,1350,900,0,0,0,0
9,10123,l,cpu,600000,120000,0
9,10123,l,ctf,T,2,30000,20000,0,0
9,10123,l,ctf,B,2,400000,200000,0,0
9,10123,l,ctf,C,2,50000,20000,0,0
9,10123,l,st,60000,0,0,1200000,0,0,20000000
9,10123,l,awl,900000,850000
9,10123,l,wl,"*job*/com.facebook.katana/x",0,f,0,0,0,800000,p,40,0,9000,800000,780000,bp,30,0,9000,780000,0,w,0,0,0
9,10123,l,jb,"com.facebook.katana/.Job",50000,40,45000,35
9,10123,l,wua,*walarm*:com.facebook.push,120
9,10123,l,pr,"com.facebook.katana",500000,100000,60000,15,1,2
9,10200,l,cpu,300000,60000,0
9,10200,l,st,3600000,0,0,100000,0,0,0
9,10200,l,wl,"push",0,f,0,0,0,60000,p,10,0,1000,60000
9,1000,l,cpu,2000000,900000,0
9,0,l,kwl,"PowerManagerService.WakeLocks",500000,300,0,0
9,0,l,kwl,"qcom_rx_wakelock",900000,1200,0,0
"""

    @Test fun batteryStatsCheckin() {
        val b = DeepParsers.batteryStats(checkin)!!
        assertEquals(36_000_000L, b.sinceChargeMs)
        assertEquals(4100, b.learnedMinMah); assertEquals(4300, b.learnedMaxMah); assertEquals(4500, b.estimatedCapacityMah)
        assertEquals(1350.0, b.dischargeMah!!, 0.01)
        val fb = b.uids.first { it.uid == 10123 }
        assertEquals(listOf("com.facebook.katana"), fb.packages)
        assertEquals(720_000L, fb.cpuMs)
        assertEquals(670_000L, fb.bgCpuMs)                 // B + C states (screen-on+off halves are the first n values), top excluded
        assertEquals(900_000L, fb.wakelockMs); assertEquals(850_000L, fb.wakelockBgMs) // awl wins over wl
        assertEquals(40, fb.jobCount); assertEquals(120, fb.alarmWakeups); assertEquals(2, fb.crashes); assertEquals(1, fb.anrs)
        val wa = b.uids.first { it.uid == 10200 }
        assertEquals(60_000L, wa.wakelockMs)              // no awl → summed from wl partial time
        assertNull(wa.bgCpuMs)                             // no per-state tables
        assertNull(wa.bgCpuBestMs)                         // was on screen, so total CPU is not "background"
        assertEquals(listOf("android", "com.android.settings"), b.uids.first { it.uid == 1000 }.packages)
        assertEquals("qcom_rx_wakelock", b.kernelWakelocks.first().name)
        assertNull(DeepParsers.batteryStats("garbage"))
    }

    @Test fun maintenanceFreezerAndKeyValues() {
        assertNotNull(DeepParsers.lastMaintenance("Storage manager\n  Last maintenance: 2026-11-02 03:14:15\n"))
        assertEquals(0L, DeepParsers.lastMaintenance("Last maintenance: 1970-01-01 01:00:00"))
        assertNull(DeepParsers.lastMaintenance("nothing here"))
        assertEquals(true, DeepParsers.freezerInUse("CachedAppOptimizer settings\n  use_compaction=true\n  use_freezer=true\n"))
        assertEquals(false, DeepParsers.freezerInUse("  use_freezer=false"))
        assertNull(DeepParsers.freezerInUse("no freezer section"))
        assertEquals(mapOf("a" to "1"), DeepParsers.keyValues("a=1\nb=\nc=null\nnoequals"))
    }

    @Test fun f2fsFlashCoolingProcesses() {
        val f = DeepParsers.f2fs("== /sys/fs/f2fs/dm-9/\ndirty_segments=7000\nfree_segments=3000\nlifetime_write_kbytes=8000000000\n== /sys/fs/f2fs/sda10/\ndirty_segments=1\nfree_segments=2\n", "dm-9")!!
        assertEquals("dm-9", f.device); assertEquals(0.7, f.fragmentation!!, 1e-9); assertEquals(8_000_000_000L, f.lifetimeWriteKb)
        assertEquals("dm-9", DeepParsers.dataDevice("/dev/block/dm-9 /data f2fs rw 0 0\n/dev/block/sda1 /cache ext4 rw 0 0"))
        val ufs = DeepParsers.flash(mapOf("/sys/devices/platform/soc/1d84000.ufshc/health_descriptor/life_time_estimation_a" to "0x02", "/sys/devices/platform/soc/1d84000.ufshc/health_descriptor/life_time_estimation_b" to "0x03"))!!
        assertEquals(3, ufs.worst); assertEquals("20–30 %", ufs.usedRange(3))
        val emmc = DeepParsers.flash(mapOf("/sys/class/mmc_host/mmc0/mmc0:0001/life_time" to "0x01 0x0B"))!!
        assertEquals(11, emmc.worst); assertEquals("rated life exceeded", emmc.usedRange(11))
        assertNull(DeepParsers.flash(emptyMap()))
        val c = DeepParsers.cooling("thermal-cpufreq-0|0|20\nvbat|2|3\n|0|0\n")
        assertEquals(2, c.size); assertTrue(c[1].active)
        val p = DeepParsers.processes("  PID   UID     TIME   RSS NAME\n  1234 1000 01:02:03 300000 system_server\n 999 10123 1-00:00:10 120 com.facebook.katana\n")
        assertEquals(3723L, p[0].cpuSec); assertEquals(86410L, p[1].cpuSec)
        assertEquals(true, DeepParsers.hwcDisabled("  h/w composer state: disabled"))
        assertEquals(false, DeepParsers.hwcDisabled("h/w composer state: enabled"))
    }

    @Test fun batteryMath() {
        assertEquals(3.85, BatteryMath.normalise(3_850_000.0, -450_000.0)!!.first, 1e-9)   // sysfs µV / µA
        assertEquals(0.45, BatteryMath.normalise(3_850_000.0, -450_000.0)!!.second, 1e-9)
        assertEquals(0.45, BatteryMath.normalise(3850.0, 450.0)!!.second, 1e-9)            // Samsung mA
        assertNull(BatteryMath.normalise(12.0, 1.0))
        val idle = List(5) { 3.90 to 0.30 }; val load = List(5) { 3.75 to 1.80 }
        assertEquals(100.0, BatteryMath.resistanceMohm(idle, load)!!, 1e-6)
        assertNull(BatteryMath.resistanceMohm(idle, List(5) { 3.89 to 0.35 })) // current step too small
    }
}
