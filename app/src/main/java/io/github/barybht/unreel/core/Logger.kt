// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.core

/**
 * Thin logging abstraction. Verbose output is restricted to debug builds and never logs user file names or URIs in release.
 */
interface Logger {
    fun debug(tag: String, message: String)

    fun warn(tag: String, message: String, throwable: Throwable? = null)

    fun error(tag: String, message: String, throwable: Throwable? = null)
}
