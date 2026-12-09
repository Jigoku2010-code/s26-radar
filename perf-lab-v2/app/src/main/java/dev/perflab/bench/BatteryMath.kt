package dev.perflab.bench

import kotlin.math.abs

object BatteryMath {
    /**
     * Normalises raw readings to volts and amps (discharge positive). Voltage arrives as µV (sysfs) or mV
     * (BatteryManager); current as µA or – on many Samsung builds – mA.
     */
    fun normalise(v: Double, c: Double): Pair<Double, Double>? {
        val volts = when { v > 1_000_000 -> v / 1e6; v > 1000 -> v / 1000; v in 2.5..5.0 -> v; else -> return null }
        val amps = abs(c).let { if (it > 20_000) it / 1e6 else it / 1000 }
        if (volts !in 2.5..5.0) return null
        return volts to amps
    }

    /** R = ΔV / ΔI from the medians of idle and load samples; null if the current step is too small to be meaningful. */
    fun resistanceMohm(idle: List<Pair<Double, Double>>, load: List<Pair<Double, Double>>): Double? {
        if (idle.size < 3 || load.size < 3) return null
        val v0 = Stats.median(idle.map { it.first }); val i0 = Stats.median(idle.map { it.second })
        val v1 = Stats.median(load.map { it.first }); val i1 = Stats.median(load.map { it.second })
        val di = i1 - i0
        if (di < 0.25) return null
        val r = (v0 - v1) / di * 1000
        return r.takeIf { it in 20.0..2000.0 }
    }
}
