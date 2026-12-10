/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.remotebuttons.fragments

import android.os.Bundle
import androidx.leanback.widget.GuidanceStylist
import androidx.leanback.widget.GuidedAction
import org.lineageos.remotebuttons.R
import org.lineageos.remotebuttons.ir.IrKey

class DoneFragment : RemoteButtonsGuidedStepFragment() {

    override fun onCreateGuidance(savedInstanceState: Bundle?) =
        GuidanceStylist.Guidance(
            getString(R.string.done_title, requireArguments().getString(ARG_BRAND)),
            getString(description()),
            getString(R.string.app_name),
            requireContext().getDrawable(R.drawable.ic_remote),
        )

    override fun onCreateActions(actions: MutableList<GuidedAction>, savedInstanceState: Bundle?) {
        actions +=
            GuidedAction.Builder(requireContext())
                .clickAction(GuidedAction.ACTION_ID_FINISH)
                .build()
    }

    /** Names the buttons that send IR. */
    private fun description(): Int {
        val keys = requireArguments().getStringArrayList(ARG_KEYS).orEmpty()
        val power = IrKey.POWER.id in keys
        val input = IrKey.INPUT.id in keys
        return when {
            power && input -> R.string.done_description_power_input
            power -> R.string.done_description
            input -> R.string.done_description_input
            else -> R.string.done_description_volume
        }
    }

    override fun onGuidedActionClicked(action: GuidedAction) {
        requireActivity().finish()
    }

    companion object {
        private const val ARG_BRAND = "brand"
        private const val ARG_KEYS = "keys"

        /** [keys]: the remote's buttons that send IR. */
        fun newInstance(brand: String, keys: Set<IrKey>) =
            DoneFragment().apply {
                arguments =
                    Bundle().apply {
                        putString(ARG_BRAND, brand)
                        putStringArrayList(ARG_KEYS, ArrayList(keys.map { it.id }))
                    }
            }
    }
}
