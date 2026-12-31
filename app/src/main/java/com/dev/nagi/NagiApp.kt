package com.dev.nagi

import android.app.Application
import com.dev.nagi.data.shell.ShizukuBridge

class NagiApp : Application() {
    override fun onCreate() {
        super.onCreate()
        ShizukuBridge.init(this)
    }
}
