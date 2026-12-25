package com.deckchop.app

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.deckchop.app.audio.AudioDecoder
import com.deckchop.app.audio.DeckAudioEngine
import com.deckchop.app.audio.DeckState
import com.deckchop.app.midi.MidiControlTarget
import com.deckchop.app.midi.MidiControllerManager
import com.deckchop.app.midi.MidiUiState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class DeckViewModel(application: Application) : AndroidViewModel(application) {
    val audioEngine = DeckAudioEngine()
    val deckState: StateFlow<DeckState> = audioEngine.state

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    val midiManager = MidiControllerManager(application) { target, value ->
        handleMidiControl(target, value)
    }
    val midiState: StateFlow<MidiUiState> = midiManager.state

    private fun handleMidiControl(target: MidiControlTarget, value: Int) {
        when (target) {
            MidiControlTarget.PLAY_PAUSE -> audioEngine.togglePlayPause()
            MidiControlTarget.CUE -> audioEngine.cue()
            MidiControlTarget.JOG_WHEEL -> {
                // Relative jog wheel: 64 is center, <64 backward, >64 forward
                val delta = if (value >= 64) (value - 64) * 600 else (value - 64) * 600
                audioEngine.jogScratch(if (delta == 0) 600 else delta)
            }
            MidiControlTarget.PITCH_FADER -> {
                val rate = 0.84f + (value / 127f) * 0.32f
                audioEngine.setPitchRate(rate)
            }
            MidiControlTarget.MASTER_VOL -> audioEngine.setMasterVolume(value / 127f)
            MidiControlTarget.LOW_GAIN -> audioEngine.setLowGain((value / 127f) * 1.5f)
            MidiControlTarget.MID_GAIN -> audioEngine.setMidGain((value / 127f) * 1.5f)
            MidiControlTarget.HIGH_GAIN -> audioEngine.setHighGain((value / 127f) * 1.5f)
            MidiControlTarget.PAD_1 -> audioEngine.triggerPad(0)
            MidiControlTarget.PAD_2 -> audioEngine.triggerPad(1)
            MidiControlTarget.PAD_3 -> audioEngine.triggerPad(2)
            MidiControlTarget.PAD_4 -> audioEngine.triggerPad(3)
            MidiControlTarget.PAD_5 -> audioEngine.triggerPad(4)
            MidiControlTarget.PAD_6 -> audioEngine.triggerPad(5)
            MidiControlTarget.PAD_7 -> audioEngine.triggerPad(6)
            MidiControlTarget.PAD_8 -> audioEngine.triggerPad(7)
        }
    }

    fun loadAudioUri(uri: Uri, title: String) {
        viewModelScope.launch {
            _isLoading.value = true
            _statusMessage.value = null
            try {
                val decoded = AudioDecoder.decode(getApplication(), uri, title)
                audioEngine.loadAudio(decoded)
            } catch (e: Exception) {
                _statusMessage.value = "Error loading audio: ${e.message}"
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun exportPadWav(padIndex: Int, outputUri: Uri) {
        val ok = audioEngine.exportChopToWav(getApplication(), padIndex, outputUri)
        _statusMessage.value = if (ok) "Exported PAD ${padIndex + 1} as WAV" else "Failed to export WAV"
    }

    fun clearStatus() {
        _statusMessage.value = null
    }

    override fun onCleared() {
        super.onCleared()
        audioEngine.release()
        midiManager.release()
    }
}
