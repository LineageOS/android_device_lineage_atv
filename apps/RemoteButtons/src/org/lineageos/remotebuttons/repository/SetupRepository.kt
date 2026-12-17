/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.remotebuttons.repository

import android.content.Context
import androidx.core.content.edit
import org.lineageos.remotebuttons.database.IrDatabase
import org.lineageos.remotebuttons.remote.RemoteProgrammers
import org.lineageos.remotebuttons.settings.IrSliceProvider
import org.lineageos.remotebuttons.settings.RemoteRegistry

/** Persistent setup state, shared by the wizard and the TV Settings page. */
class SetupRepository(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * The code sets for the remote at [address], by default the one that was last programmed, or
     * else for the first remote with infrared: each remote family has its own code format.
     */
    fun database(address: String? = remoteAddress): IrDatabase {
        val remote = address ?: RemoteRegistry.irRemotes(appContext).sorted().firstOrNull()
        val factory =
            remote?.let {
                RemoteProgrammers.factory(appContext, RemoteRegistry.programmer(appContext, it))
            } ?: RemoteProgrammers.factories(appContext).first()
        return factory.database(appContext)
    }

    /** Address of the remote that was last programmed. */
    var remoteAddress: String?
        get() = prefs.getString(KEY_REMOTE, null)
        set(value) = prefs.edit { putString(KEY_REMOTE, value) }

    /** Human-readable description of what the remote currently controls, or null. */
    val configured: String?
        get() = prefs.getString(KEY_CONFIGURED, null)

    fun setConfigured(description: String?) {
        prefs.edit(commit = true) { putString(KEY_CONFIGURED, description) }
        IrSliceProvider.notifyChanged(appContext)
    }

    private companion object {
        const val PREFS = "setup"
        const val KEY_REMOTE = "remote_address"
        const val KEY_CONFIGURED = "configured"
    }
}
