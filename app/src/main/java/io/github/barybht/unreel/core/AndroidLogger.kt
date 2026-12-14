// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.core

import android.util.Log
import io.github.barybht.unreel.BuildConfig

class AndroidLogger : Logger {
    override fun debug(tag: String, message: String) {
        if (BuildConfig.DEBUG) {
            Log.d(tag, message)
        }
    }

    override fun warn(tag: String, message: String, throwable: Throwable?) {
        if (BuildConfig.DEBUG) {
            Log.w(tag, message, throwable)
        }
    }

    override fun error(tag: String, message: String, throwable: Throwable?) {
        if (BuildConfig.DEBUG) {
            Log.e(tag, message, throwable)
        } else {
            Log.e(tag, message)
        }
    }
}
