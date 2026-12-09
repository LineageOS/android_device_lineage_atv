/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.remotebuttons.remote

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log

/**
 * Finds the paired remote and the [RemoteProgrammer] that can program it, among the factories the
 * app declares in its manifest (see [RemoteProgrammer]).
 */
@SuppressLint("MissingPermission")
class RemoteProgrammers(private val context: Context) {

    class NoRemoteException : Exception("No paired remote supports IR programming")

    data class Remote(val address: String, val programmer: RemoteProgrammer)

    private val adapter
        get() = context.getSystemService(BluetoothManager::class.java).adapter

    /**
     * Opens a session with the remote at [address], or with the first paired remote that exposes a
     * supported service when [address] is null, and runs [block] with it.
     */
    suspend fun <T> withRemote(address: String?, block: suspend (Remote, GattSession) -> T): T {
        val candidates =
            adapter.bondedDevices
                .filter {
                    it.type == BluetoothDevice.DEVICE_TYPE_LE ||
                        it.type == BluetoothDevice.DEVICE_TYPE_DUAL
                }
                .filter { address == null || it.address == address }
        for (device in candidates) {
            val session =
                runCatching { GattSession.open(context, device) }
                    .onFailure { Log.w(TAG, "Cannot connect to ${device.address}", it) }
                    .getOrNull() ?: continue
            session.use {
                val factory = factoryFor(context, session) ?: return@use
                return block(Remote(device.address, factory.create()), session)
            }
        }
        throw NoRemoteException()
    }

    /**
     * Read-only diagnostics: lists the services of every paired LE device and which programmer
     * matches. Nothing is written to the remotes.
     */
    suspend fun describe(): String =
        buildString {
                appendLine("programmers: ${factories(context).map { it.javaClass.name }}")
                for (device in
                    adapter.bondedDevices.filter {
                        it.type != BluetoothDevice.DEVICE_TYPE_CLASSIC
                    }) {
                    appendLine("${device.name} ${device.address}")
                    val session =
                        runCatching { GattSession.open(context, device) }
                            .onFailure { appendLine("  cannot connect: ${it.message}") }
                            .getOrNull() ?: continue
                    session.use {
                        session.services.forEach { service ->
                            appendLine("  service ${service.uuid}")
                            service.characteristics.forEach {
                                appendLine(
                                    "    characteristic ${it.uuid} properties=0x%x"
                                        .format(it.properties)
                                )
                            }
                        }
                        val match = factoryFor(context, session)?.javaClass?.name ?: "none"
                        appendLine("  programmer: $match")
                    }
                }
            }
            .also { report -> report.lines().forEach { Log.i(TAG, it) } }

    companion object {
        private const val TAG = "RemoteProgrammers"

        /** Prefix of the `<meta-data>` names that declare a [RemoteProgrammer.Factory]. */
        const val META_DATA_PREFIX = "org.lineageos.remotebuttons.programmer."

        @Volatile private var factories: List<RemoteProgrammer.Factory>? = null

        /** The factories declared in the manifest, sorted by meta-data name. */
        fun factories(context: Context): List<RemoteProgrammer.Factory> =
            factories
                ?: synchronized(this) {
                    factories ?: loadFactories(context).also { factories = it }
                }

        /** The declared factory of class [name], if any. */
        fun factory(context: Context, name: String?) =
            factories(context).firstOrNull { it.javaClass.name == name }

        /** The first factory whose programmer supports [session]'s remote. */
        fun factoryFor(context: Context, session: GattSession) =
            factories(context).firstOrNull { it.supports(session) }

        private fun loadFactories(context: Context): List<RemoteProgrammer.Factory> {
            val metaData =
                context.packageManager
                    .getApplicationInfo(
                        context.packageName,
                        PackageManager.ApplicationInfoFlags.of(
                            PackageManager.GET_META_DATA.toLong()
                        ),
                    )
                    .metaData ?: return emptyList()
            return metaData
                .keySet()
                .filter { it.startsWith(META_DATA_PREFIX) }
                .sorted()
                .mapNotNull { key ->
                    val className = metaData.getString(key)
                    runCatching {
                            Class.forName(className!!)
                                .asSubclass(RemoteProgrammer.Factory::class.java)
                                .getDeclaredConstructor()
                                .newInstance()
                        }
                        .onFailure { Log.e(TAG, "Cannot load programmer $key=$className", it) }
                        .getOrNull()
                }
                .also { if (it.isEmpty()) Log.e(TAG, "No remote programmer declared") }
        }
    }
}
