/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.remotebuttons.viewmodels

import android.app.Application
import android.media.AudioManager
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.lineageos.remotebuttons.audio.HdmiVolume
import org.lineageos.remotebuttons.audio.TestTone
import org.lineageos.remotebuttons.database.Brand
import org.lineageos.remotebuttons.ir.CodeSet
import org.lineageos.remotebuttons.ir.DeviceType
import org.lineageos.remotebuttons.ir.IrKey
import org.lineageos.remotebuttons.remote.RemoteProgrammer
import org.lineageos.remotebuttons.remote.RemoteProgrammers
import org.lineageos.remotebuttons.repository.SetupRepository

class SetupViewModel(application: Application) : AndroidViewModel(application) {

    sealed interface Pairing {
        data object Idle : Pairing

        /** Sending code set [index] of [count] to the remote. */
        data class Programming(val index: Int, val count: Int) : Pairing

        /** The remote has code set [index]; waiting for the user to try the volume buttons. */
        data class Ready(val index: Int, val count: Int) : Pairing

        /** The volume works with code set [index]; waiting for the user to try [key]. */
        data class Checking(val index: Int, val count: Int, val key: IrKey) : Pairing

        data class Error(val index: Int, val count: Int, val message: String) : Pairing

        /** The code set is kept; [keys] send IR. */
        data class Done(val keys: Set<IrKey>) : Pairing

        /** Every code set of the brand was tried. */
        data object Exhausted : Pairing
    }

    val repository = SetupRepository(application)

    /**
     * The remote to program: the one just paired when the setup was opened for it, or else the
     * programmable remote the user navigates the setup with. When neither is known, the one
     * programmed last, see [SetupRepository.remoteAddress].
     */
    var targetAddress: String? = null

    private val remoteAddress: String?
        get() = targetAddress ?: repository.remoteAddress
    private val programmers = RemoteProgrammers(application)
    private val tone = TestTone(application)
    private val audioManager = application.getSystemService(AudioManager::class.java)

    private val _pairing = MutableStateFlow<Pairing>(Pairing.Idle)
    val pairing = _pairing.asStateFlow()

    private var codeSets: List<CodeSet> = emptyList()

    /** What the remote was last programmed with, and the buttons it has. */
    private var programmed: CodeSet? = null
    private var remoteKeys: Set<IrKey> = emptySet()

    /** The keys of [programmed] still to try after the volume. */
    private var checks: List<IrKey> = emptyList()
    private var brand: Brand? = null
    private var job: Job? = null

    suspend fun brands(type: DeviceType) = repository.database(remoteAddress).brands(type)

    suspend fun popularBrands(type: DeviceType) =
        repository.database(remoteAddress).popularBrands(type)

    fun startPairing(type: DeviceType, brand: Brand) {
        this.brand = brand
        job?.cancel()
        job =
            viewModelScope.launch {
                codeSets = repository.database(remoteAddress).codeSets(type, brand)
                tryCodeSet(0)
            }
    }

    val codeSetCount
        get() = codeSets.size

    /** "No": the volume or power did not respond, move on to the next code set. */
    fun next() {
        val current = currentIndex() ?: return
        if (current + 1 >= codeSets.size) {
            tone.stop()
            _pairing.value = Pairing.Exhausted
        } else {
            tryCodeSet(current + 1)
        }
    }

    fun retry() = tryCodeSet(currentIndex() ?: 0)

    fun restart() = tryCodeSet(0)

    fun pick(index: Int) = tryCodeSet(index)

    /** "Yes": the volume works; try the other keys of the code set in the remote. */
    fun confirm() {
        tone.stop()
        val index = currentIndex() ?: return
        _pairing.value = nextCheck(index)
    }

    /** "Yes": the key being checked works. */
    fun checkPassed() {
        val state = _pairing.value as? Pairing.Checking ?: return
        checks = checks.drop(1)
        _pairing.value = nextCheck(state.index)
    }

    /** "No" for the key being checked, keeping the rest: the remote sends Bluetooth for it. */
    fun checkFailed() {
        val state = _pairing.value as? Pairing.Checking ?: return
        val codeSet = programmed ?: return
        program(state.index, codeSet.copy(keys = codeSet.keys - state.key)) {
            checks = checks.drop(1)
            nextCheck(state.index)
        }
    }

    private fun nextCheck(index: Int): Pairing =
        checks.firstOrNull()?.let { Pairing.Checking(index, codeSets.size, it) } ?: finish(index)

    /** Keeps the code set in the remote. */
    private fun finish(index: Int): Pairing {
        // The remote now sets the TV's volume, so like Xiaomi's setup leave the box at full volume.
        audioManager.setStreamVolume(
            AudioManager.STREAM_MUSIC,
            audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC),
            0,
        )
        HdmiVolume.setControlledByTv(getApplication(), true)
        repository.setConfigured("${brand?.name} (${codeSets[index].id.substringAfterLast('/')})")
        return Pairing.Done(programmed?.keys.orEmpty().keys intersect remoteKeys)
    }

    fun stopPairing() {
        job?.cancel()
        tone.stop()
        _pairing.value = Pairing.Idle
    }

    /** Clears the remote's IR codes. */
    suspend fun clear(): Result<Unit> =
        try {
            programmers.withRemote(remoteAddress) { remote, session ->
                remote.programmer.clear(session)
            }
            repository.setConfigured(null)
            HdmiVolume.setControlledByTv(getApplication(), false)
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Clearing the remote failed", e)
            Result.failure(e)
        }

    private fun currentIndex() =
        when (val p = _pairing.value) {
            is Pairing.Programming -> p.index
            is Pairing.Ready -> p.index
            is Pairing.Checking -> p.index
            is Pairing.Error -> p.index
            else -> null
        }

    private fun tryCodeSet(index: Int) {
        val codeSet = codeSets[index]
        program(index, codeSet) { programmer ->
            checks = CHECKED_KEYS.filter { it in programmer.keys && it in codeSet.keys }
            tone.start()
            Pairing.Ready(index, codeSets.size)
        }
    }

    /** Sends [codeSet] to the remote, then moves to the state [then] returns. */
    private fun program(index: Int, codeSet: CodeSet, then: (RemoteProgrammer) -> Pairing) {
        job?.cancel()
        tone.stop()
        val count = codeSets.size
        _pairing.value = Pairing.Programming(index, count)
        job =
            viewModelScope.launch {
                _pairing.value =
                    try {
                        val programmer =
                            programmers.withRemote(remoteAddress) { remote, session ->
                                check(remote.programmer.supports(codeSet)) {
                                    "This remote cannot send these codes"
                                }
                                remote.programmer.program(session, codeSet)
                                repository.remoteAddress = remote.address
                                remote.programmer
                            }
                        programmed = codeSet
                        remoteKeys = programmer.keys
                        then(programmer)
                    } catch (e: CancellationException) {
                        // Superseded by another attempt or by leaving the step: not a failure.
                        throw e
                    } catch (e: Exception) {
                        Log.e(TAG, "Programming code set $index failed", e)
                        // The remote may have been paired again under a new address.
                        repository.remoteAddress = null
                        Pairing.Error(index, count, e.message ?: e.toString())
                    }
            }
    }

    override fun onCleared() {
        tone.stop()
    }

    private companion object {
        const val TAG = "SetupViewModel"

        /** Keys tried after the volume, in this order, when the remote and code set have them. */
        val CHECKED_KEYS = listOf(IrKey.POWER, IrKey.INPUT)
    }
}
