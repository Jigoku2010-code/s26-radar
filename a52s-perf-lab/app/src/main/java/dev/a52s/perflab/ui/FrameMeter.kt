package dev.a52s.perflab.ui

import android.content.Context
import android.hardware.display.DisplayManager
import android.view.Choreographer
import android.view.Display
import dev.a52s.perflab.bench.FrameStats
import dev.a52s.perflab.bench.Stats
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/**
 * Measures frame-to-frame intervals on the UI thread with Choreographer while an animation is on
 * screen. Intervals longer than 1.5 × the vsync period are counted as missed frames.
 */
object FrameMeter {
    suspend fun measure(ctx: Context, durationMs: Long): FrameStats = withContext(Dispatchers.Main) {
        val hz = ctx.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)?.refreshRate ?: 60f
        val intervals = ArrayList<Double>()
        suspendCancellableCoroutine { cont ->
            val choreographer = Choreographer.getInstance()
            var last = 0L
            var start = 0L
            val cb = object : Choreographer.FrameCallback {
                override fun doFrame(t: Long) {
                    if (start == 0L) start = t
                    if (last != 0L) intervals += (t - last) / 1e6
                    last = t
                    if ((t - start) / 1_000_000 < durationMs && cont.isActive) choreographer.postFrameCallback(this) else if (cont.isActive) cont.resume(Unit)
                }
            }
            choreographer.postFrameCallback(cb)
            cont.invokeOnCancellation { choreographer.removeFrameCallback(cb) }
        }
        val period = 1000.0 / hz
        FrameStats(
            frames = intervals.size,
            p50Ms = Stats.percentile(intervals, 50.0), p95Ms = Stats.percentile(intervals, 95.0), p99Ms = Stats.percentile(intervals, 99.0),
            missedPct = if (intervals.isEmpty()) 0.0 else 100.0 * intervals.count { it > period * 1.5 } / intervals.size,
            refreshHz = hz,
        )
    }
}
