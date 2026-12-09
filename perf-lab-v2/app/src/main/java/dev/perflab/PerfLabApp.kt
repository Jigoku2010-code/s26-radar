package dev.perflab

import android.app.Application
import dev.perflab.privileged.Privileged

class PerfLabApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Privileged.init()
    }
}
