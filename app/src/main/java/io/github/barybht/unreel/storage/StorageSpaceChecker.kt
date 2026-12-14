// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.storage

import android.content.Context
import android.os.Environment
import android.os.PowerManager
import android.os.StatFs

/**
 * Abstraction for querying available storage and power saver state so ViewModels stay testable.
 */
interface DeviceEnvironment {
    fun availableStorageBytes(): Long

    fun isBatterySaverEnabled(): Boolean
}

class AndroidDeviceEnvironment(private val context: Context) : DeviceEnvironment {
    override fun availableStorageBytes(): Long = runCatching {
        val stats = StatFs(Environment.getExternalStorageDirectory().path)
        stats.availableBytes
    }.getOrDefault(-1L)

    override fun isBatterySaverEnabled(): Boolean {
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        return powerManager?.isPowerSaveMode == true
    }
}
