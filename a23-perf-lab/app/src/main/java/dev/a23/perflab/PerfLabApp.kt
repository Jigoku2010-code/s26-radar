package dev.a23.perflab

import android.app.Application
import dev.a23.perflab.privileged.Privileged

class PerfLabApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Privileged.init()
    }
}
