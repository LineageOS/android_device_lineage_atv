/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.remotebuttons.settings

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.lineageos.remotebuttons.MainActivity
import org.lineageos.remotebuttons.remote.GattSession
import org.lineageos.remotebuttons.remote.RemoteProgrammer
import org.lineageos.remotebuttons.remote.RemoteProgrammers

/**
 * Keeps [RemoteRegistry] up to date: a bonded Bluetooth LE device is checked for an infrared
 * service the first time it connects, and remembered until it is unpaired. Each programmer can also
 * read the remote then, see [RemoteProgrammer.Factory.onFirstConnection]. A remote that can be
 * programmed opens the button setup right after it was paired.
 *
 * Bond state changes are not delivered to manifest receivers, but unpairing first disconnects the
 * device, so remembered devices that are no longer bonded are dropped shortly after a disconnect.
 */
@SuppressLint("MissingPermission")
class RemotePresenceReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val appContext = context.applicationContext
        val device =
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        when (intent.action) {
            BluetoothDevice.ACTION_ACL_CONNECTED -> {
                if (device == null || device.type == BluetoothDevice.DEVICE_TYPE_CLASSIC) return
                if (device.address in RemoteRegistry.devices(appContext)) return
                val pending = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        check(appContext, device)
                    } finally {
                        pending.finish()
                    }
                }
            }

            BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                if (device == null || device.address !in RemoteRegistry.devices(appContext)) return
                RemoteRegistry.retainBonded(appContext)
                if (device.address !in RemoteRegistry.devices(appContext)) return
                val pending = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        // The bond may be removed just after the link goes down.
                        delay(UNPAIR_DELAY_MS)
                        RemoteRegistry.retainBonded(appContext)
                    } finally {
                        pending.finish()
                    }
                }
            }

            // Also catches remotes unpaired while this receiver could not hear about it.
            Intent.ACTION_BOOT_COMPLETED -> RemoteRegistry.retainBonded(appContext)
        }
    }

    private suspend fun check(context: Context, device: BluetoothDevice) {
        // A remote being paired connects before the bond is complete, and its services cannot be
        // read until then. Nothing checks it again while it stays connected, so wait for the bond.
        if (!awaitBond(device)) {
            Log.i(TAG, "${device.address} is not bonded, checking it on its next connection")
            return
        }
        for (attempt in 1..CHECK_ATTEMPTS) {
            val result = runCatching {
                GattSession.open(context, device).use { session ->
                    val factory = RemoteProgrammers.factoryFor(context, session)
                    RemoteRegistry.add(context, device.address, factory?.javaClass?.name)
                    RemoteProgrammers.factories(context).forEach {
                        runCatching { it.onFirstConnection(session, device) }
                            .onFailure { e -> Log.w(TAG, "${it.javaClass.name} failed", e) }
                    }
                    factory != null
                }
            }
            if (result.isSuccess) {
                // Opened once the session is closed, as the setup connects to the remote itself.
                if (result.getOrThrow()) offerSetup(context, device)
                return
            }
            Log.w(
                TAG,
                "Cannot check ${device.address} (attempt $attempt)",
                result.exceptionOrNull(),
            )
            if (attempt < CHECK_ATTEMPTS) delay(RETRY_DELAY_MS)
        }
    }

    /**
     * Opens the button setup for a remote that was just paired and can be programmed, as the user
     * is holding it now. Not while the setup wizard runs, which has its own step for it. Only
     * happens once per pairing: a remote is checked again only after it was unpaired.
     */
    private fun offerSetup(context: Context, device: BluetoothDevice) {
        if (Settings.Secure.getInt(context.contentResolver, TV_USER_SETUP_COMPLETE, 0) == 0) return
        Log.i(TAG, "${device.address} can be programmed, opening the button setup")
        val intent =
            Intent(context, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_START, MainActivity.START_SETUP)
                .putExtra(MainActivity.EXTRA_ADDRESS, device.address)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        runCatching { context.startActivity(intent) }
            .onFailure { Log.w(TAG, "Cannot open the button setup", it) }
    }

    /** Waits until [device] is bonded, for at most [BOND_TIMEOUT_MS]. */
    private suspend fun awaitBond(device: BluetoothDevice): Boolean =
        withTimeoutOrNull(BOND_TIMEOUT_MS) {
            while (device.bondState != BluetoothDevice.BOND_BONDED) delay(BOND_POLL_MS)
            true
        } ?: false

    private companion object {
        const val TAG = "RemotePresence"
        const val UNPAIR_DELAY_MS = 3_000L

        // Together with GattSession's timeouts, this stays below the 60s a background broadcast
        // may take with goAsync().
        const val BOND_TIMEOUT_MS = 15_000L
        const val BOND_POLL_MS = 500L
        const val CHECK_ATTEMPTS = 2
        const val RETRY_DELAY_MS = 2_000L

        // Settings.Secure.TV_USER_SETUP_COMPLETE, hidden
        const val TV_USER_SETUP_COMPLETE = "tv_user_setup_complete"
    }
}
