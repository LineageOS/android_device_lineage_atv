/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.remotebuttons

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.fragment.app.FragmentActivity
import androidx.leanback.app.GuidedStepSupportFragment
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import org.lineageos.remotebuttons.fragments.ClearFragment
import org.lineageos.remotebuttons.fragments.NoticeFragment
import org.lineageos.remotebuttons.fragments.WelcomeFragment
import org.lineageos.remotebuttons.remote.RemoteProgrammers
import org.lineageos.remotebuttons.settings.RemoteRegistry
import org.lineageos.remotebuttons.viewmodels.SetupViewModel

class MainActivity : FragmentActivity() {

    private val viewModel: SetupViewModel by viewModels()

    private val requestBluetooth =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            if (!it) {
                Toast.makeText(this, R.string.permission_needed, Toast.LENGTH_LONG).show()
                finish()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) !=
                PackageManager.PERMISSION_GRANTED
        ) {
            requestBluetooth.launch(Manifest.permission.BLUETOOTH_CONNECT)
        }
        if (savedInstanceState == null) {
            intent.getStringExtra(EXTRA_ADDRESS)?.let { viewModel.targetAddress = it }
            // A step opened from the TV Settings page is the root, so leaving it returns there.
            val root = startStep(intent)
            GuidedStepSupportFragment.addAsRoot(
                this,
                root ?: WelcomeFragment(),
                android.R.id.content,
            )
            if (root == null) openStart(intent)
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // Without a remote given by the intent, program the one the user navigates with: its first
        // key press here, at the latest the one continuing past the first step, comes before any
        // programming.
        if (viewModel.targetAddress == null) {
            programmableRemoteOf(event)?.let { viewModel.targetAddress = it }
        }
        return super.dispatchKeyEvent(event)
    }

    /**
     * The address of the programmable remote that sent [event], if it can be told: input devices
     * are named after the Bluetooth device, with a suffix such as " Keyboard" for each of its HID
     * applications. The input device's own Bluetooth address is not part of the API.
     */
    @SuppressLint("MissingPermission")
    private fun programmableRemoteOf(event: KeyEvent): String? {
        val name = event.device?.takeIf { it.isExternal }?.name ?: return null
        val irRemotes = RemoteRegistry.irRemotes(this)
        val adapter = getSystemService(BluetoothManager::class.java).adapter ?: return null
        return runCatching {
                adapter.bondedDevices
                    .filter { it.address in irRemotes }
                    .filter { device ->
                        device.name?.let { name == it || name.startsWith("$it ") } == true
                    }
                    // Remotes of the same model share a name: keep the previous choice then.
                    .singleOrNull()
                    ?.address
            }
            .getOrNull()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openStart(intent)
    }

    /** Opens the step requested by the TV Settings page, if any. */
    private fun openStart(intent: Intent) {
        if (intent.getStringExtra(EXTRA_START) == START_PROBE) {
            // Diagnostics for porting: `am start -n <package>/.MainActivity --es start probe`.
            lifecycleScope.launch { RemoteProgrammers(this@MainActivity).describe() }
            return
        }
        val step = startStep(intent) ?: return
        GuidedStepSupportFragment.add(supportFragmentManager, step)
    }

    private fun startStep(intent: Intent): GuidedStepSupportFragment? =
        when (intent.getStringExtra(EXTRA_START)) {
            START_SETUP -> NoticeFragment()
            START_CLEAR -> ClearFragment()
            else -> null
        }

    companion object {
        /** Step to open from the TV Settings page: [START_SETUP] or [START_CLEAR]. */
        const val EXTRA_START = "start"
        const val START_SETUP = "setup"
        const val START_CLEAR = "clear"
        const val START_PROBE = "probe"

        /** Bluetooth address of the remote to program, if not the one programmed last. */
        const val EXTRA_ADDRESS = "address"
    }
}
