package dev.a52s.perflab

import android.app.Application
import dev.a52s.perflab.privileged.Privileged

class PerfLabApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Privileged.init()
    }
}
