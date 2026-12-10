/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.remotebuttons.ir

/**
 * Remote buttons that can be programmed to send IR. [id] is also the code set column; code sets may
 * lack [INPUT], and remotes without the button ignore it.
 */
enum class IrKey(val id: String) {
    POWER("power"),
    VOLUME_UP("vol_up"),
    VOLUME_DOWN("vol_down"),
    INPUT("input");

    companion object {
        fun fromId(id: String) = entries.firstOrNull { it.id == id }
    }
}
