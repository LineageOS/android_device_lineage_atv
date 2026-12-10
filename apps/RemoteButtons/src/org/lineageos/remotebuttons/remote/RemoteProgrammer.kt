/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.remotebuttons.remote

import android.bluetooth.BluetoothDevice
import android.content.Context
import java.util.UUID
import org.lineageos.remotebuttons.database.IrDatabase
import org.lineageos.remotebuttons.ir.CodeSet
import org.lineageos.remotebuttons.ir.IrKey

/**
 * Programs the IR buttons of one family of Bluetooth remotes.
 *
 * This is the only part that depends on the remote. To support another remote, implement this
 * interface and a [Factory] with a public no-argument constructor, and declare the factory in the
 * app's manifest, inside `<application>`:
 * ```
 * <meta-data
 *     android:name="org.lineageos.remotebuttons.programmer.<name>"
 *     android:value="<factory class name>" />
 * ```
 *
 * See [RemoteProgrammers].
 */
interface RemoteProgrammer {
    /** The buttons the remote can send IR from; it ignores the other keys of code sets. */
    val keys: Set<IrKey>
        get() = setOf(IrKey.POWER, IrKey.VOLUME_UP, IrKey.VOLUME_DOWN)

    /** Whether every code of [codeSet] can be sent to this remote. */
    fun supports(codeSet: CodeSet): Boolean

    /** Makes the remote send [codeSet]'s codes from those of its buttons it has. */
    suspend fun program(session: GattSession, codeSet: CodeSet)

    /** Makes the remote stop sending IR. */
    suspend fun clear(session: GattSession)

    interface Factory {
        /** The GATT service a remote of this family exposes for IR programming. */
        val serviceUuid: UUID

        /** Whether [session]'s remote can be programmed by this family's programmer. */
        fun supports(session: GattSession) = session.hasService(serviceUuid)

        fun create(): RemoteProgrammer

        /** The code sets in this family's format. */
        fun database(context: Context): IrDatabase

        /**
         * Called once when [device] first connects, with a session to it, whether or not it
         * [supports] programming; for instance to publish its firmware version.
         */
        suspend fun onFirstConnection(session: GattSession, device: BluetoothDevice) {}
    }
}
