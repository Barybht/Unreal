// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel

import android.app.Application
import io.github.barybht.unreel.core.PerfLogStore

class UnreelApplication : Application() {
    val container: AppContainer by lazy { AppContainer(this) }

    override fun onCreate() {
        super.onCreate()
        if (BuildConfig.DEBUG) {
            PerfLogStore.init(this)
        }
        container.thumbCache.cleanupStaleOnStartup()
        val recorder = container.crashRecorder
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching { recorder.recordUncaughtCrash(throwable) }
            previousHandler?.uncaughtException(thread, throwable)
        }
    }
}
