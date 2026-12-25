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
    val deckA = DeckAudioEngine()
    val deckB = DeckAudioEngine()

    val deckAState: StateFlow<DeckState> = deckA.state
    val deckBState: StateFlow<DeckState> = deckB.state

    private val _crossfader = MutableStateFlow(0.5f) // 0f = Deck A, 1f = Deck B
    val crossfader: StateFlow<Float> = _crossfader.asStateFlow()

    private val _activeMidiDeck = MutableStateFlow(0) // 0 = Deck A, 1 = Deck B
    val activeMidiDeck: StateFlow<Int> = _activeMidiDeck.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    private var deckAVolume = 1.0f
    private var deckBVolume = 1.0f

    val midiManager = MidiControllerManager(application) { target, value ->
        handleMidiControl(target, value)
    }
    val midiState: StateFlow<MidiUiState> = midiManager.state

    fun setActiveMidiDeck(deckIndex: Int) {
        _activeMidiDeck.value = deckIndex.coerceIn(0, 1)
    }

    fun setCrossfader(value: Float) {
        val cf = value.coerceIn(0f, 1f)
        _crossfader.value = cf
        applyMixerVolumes()
    }

    fun setDeckVolume(deckIndex: Int, vol: Float) {
        val v = vol.coerceIn(0f, 1f)
        if (deckIndex == 0) {
            deckAVolume = v
        } else {
            deckBVolume = v
        }
        applyMixerVolumes()
    }

    private fun applyMixerVolumes() {
        val cf = _crossfader.value
        val gainA = if (cf <= 0.5f) 1f else (1f - (cf - 0.5f) * 2f)
        val gainB = if (cf >= 0.5f) 1f else (cf * 2f)
        deckA.setMasterVolume(deckAVolume * gainA)
        deckB.setMasterVolume(deckBVolume * gainB)
    }

    private fun activeEngine(): DeckAudioEngine = if (_activeMidiDeck.value == 0) deckA else deckB

    private fun handleMidiControl(target: MidiControlTarget, value: Int) {
        val engine = activeEngine()
        when (target) {
            MidiControlTarget.PLAY_PAUSE -> engine.togglePlayPause()
            MidiControlTarget.CUE -> engine.cue()
            MidiControlTarget.JOG_WHEEL -> {
                val delta = (value - 64) * 600
                engine.jogScratch(if (delta == 0) 600 else delta)
            }
            MidiControlTarget.PITCH_FADER -> {
                val rate = 0.84f + (value / 127f) * 0.32f
                engine.setPitchRate(rate)
            }
            MidiControlTarget.MASTER_VOL -> setDeckVolume(_activeMidiDeck.value, value / 127f)
            MidiControlTarget.LOW_GAIN -> engine.setLowGain((value / 127f) * 1.5f)
            MidiControlTarget.MID_GAIN -> engine.setMidGain((value / 127f) * 1.5f)
            MidiControlTarget.HIGH_GAIN -> engine.setHighGain((value / 127f) * 1.5f)
            MidiControlTarget.PAD_1 -> engine.triggerPad(0)
            MidiControlTarget.PAD_2 -> engine.triggerPad(1)
            MidiControlTarget.PAD_3 -> engine.triggerPad(2)
            MidiControlTarget.PAD_4 -> engine.triggerPad(3)
            MidiControlTarget.PAD_5 -> engine.triggerPad(4)
            MidiControlTarget.PAD_6 -> engine.triggerPad(5)
            MidiControlTarget.PAD_7 -> engine.triggerPad(6)
            MidiControlTarget.PAD_8 -> engine.triggerPad(7)
        }
    }

    fun loadAudioUri(deckIndex: Int, uri: Uri, title: String) {
        viewModelScope.launch {
            _isLoading.value = true
            _statusMessage.value = null
            try {
                val decoded = AudioDecoder.decode(getApplication(), uri, title)
                if (deckIndex == 0) deckA.loadAudio(decoded) else deckB.loadAudio(decoded)
                applyMixerVolumes()
            } catch (e: Exception) {
                _statusMessage.value = "Error cargando audio: ${e.message}"
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun exportPadWav(deckIndex: Int, padIndex: Int, outputUri: Uri) {
        val engine = if (deckIndex == 0) deckA else deckB
        val ok = engine.exportChopToWav(getApplication(), padIndex, outputUri)
        val deckName = if (deckIndex == 0) "Deck A" else "Deck B"
        _statusMessage.value = if (ok) {
            "Guardado: $deckName - PAD ${padIndex + 1} (.wav)"
        } else {
            "No se pudo guardar el chop"
        }
    }

    fun clearStatus() {
        _statusMessage.value = null
    }

    override fun onCleared() {
        super.onCleared()
        deckA.release()
        deckB.release()
        midiManager.release()
    }
}
