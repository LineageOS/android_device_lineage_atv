/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.remotebuttons.settings

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import org.lineageos.remotebuttons.SetupWizardActivity
import org.lineageos.remotebuttons.remote.RemoteProgrammer

/**
 * The paired Bluetooth LE devices already checked, and the remotes among them that can be
 * programmed with infrared codes, with the [RemoteProgrammer.Factory] that programs them; some
 * remotes only have Bluetooth. Keeps the matching TV
 * Settings entry and Setup Wizard step enabled while there is one: TV Settings hides an entry while
 * its provider cannot be resolved, and the setup wizards skip disabled steps.
 */
object RemoteRegistry {
    private const val PREFS = "remote_presence"
    private const val KEY_DEVICES = "devices"
    private const val KEY_IR_REMOTES = "ir_remotes"
    private const val KEY_PROGRAMMER_PREFIX = "programmer_"

    // Shown for remotes with infrared only
    private val IR_COMPONENTS: List<Class<*>> =
        listOf(IrSliceProvider::class.java, SetupWizardActivity::class.java)

    // TV Settings' "Remotes & Accessories" slice, which checks whether IrSliceProvider is enabled.
    private val TV_SETTINGS_ACCESSORIES_SLICE_URI: Uri =
        Uri.parse("content://com.android.tv.settings.accessories.sliceprovider/general")

    fun devices(context: Context): Set<String> = get(context, KEY_DEVICES)

    fun irRemotes(context: Context): Set<String> = get(context, KEY_IR_REMOTES)

    /** Class name of the [RemoteProgrammer.Factory] that programs the remote at [address]. */
    fun programmer(context: Context, address: String): String? =
        prefs(context).getString(KEY_PROGRAMMER_PREFIX + address, null)

    /**
     * Remembers the device at [address], and that [programmer] programs it, or that it has no
     * infrared when null.
     */
    fun add(context: Context, address: String, programmer: String?) {
        val ir = irRemotes(context).let { if (programmer != null) it + address else it - address }
        prefs(context).edit().putString(KEY_PROGRAMMER_PREFIX + address, programmer).apply()
        save(context, devices(context) + address, ir)
    }

    /**
     * Forgets remembered devices that are no longer bonded. Does nothing while Bluetooth is off, as
     * no device is reported as bonded then.
     */
    @SuppressLint("MissingPermission")
    fun retainBonded(context: Context) {
        val adapter = context.getSystemService(BluetoothManager::class.java).adapter
        if (adapter?.isEnabled != true) return
        retain(context, adapter.bondedDevices.map { it.address })
    }

    /** Forgets the devices not in [bonded]. */
    fun retain(context: Context, bonded: Collection<String>) {
        val editor = prefs(context).edit()
        (devices(context) - bonded.toSet()).forEach { editor.remove(KEY_PROGRAMMER_PREFIX + it) }
        editor.apply()
        save(
            context,
            devices(context).filter { it in bonded }.toSet(),
            irRemotes(context).filter { it in bonded }.toSet(),
        )
    }

    private fun save(context: Context, devices: Set<String>, irRemotes: Set<String>) {
        prefs(context)
            .edit()
            .putStringSet(KEY_DEVICES, devices)
            .putStringSet(KEY_IR_REMOTES, irRemotes)
            .apply()
        enable(context, IR_COMPONENTS, irRemotes.isNotEmpty())
    }

    private fun enable(context: Context, components: List<Class<*>>, enabled: Boolean) {
        val state =
            if (enabled) {
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            } else {
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            }
        var changed = false
        for (component in components) {
            val name = ComponentName(context, component)
            if (context.packageManager.getComponentEnabledSetting(name) != state) {
                context.packageManager.setComponentEnabledSetting(
                    name,
                    state,
                    PackageManager.DONT_KILL_APP,
                )
                changed = true
            }
        }
        if (changed) {
            runCatching {
                context.contentResolver.notifyChange(TV_SETTINGS_ACCESSORIES_SLICE_URI, null)
            }
        }
    }

    private fun get(context: Context, key: String): Set<String> =
        prefs(context).getStringSet(key, null).orEmpty()

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
