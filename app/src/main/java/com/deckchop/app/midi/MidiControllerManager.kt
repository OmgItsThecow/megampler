package com.deckchop.app.midi

import android.content.Context
import android.media.midi.MidiDevice
import android.media.midi.MidiDeviceInfo
import android.media.midi.MidiManager
import android.media.midi.MidiOutputPort
import android.media.midi.MidiReceiver
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class MidiControlTarget(val displayName: String) {
    PLAY_PAUSE("Play / Pause"),
    CUE("Cue"),
    JOG_WHEEL("Jog Wheel (CC)"),
    PITCH_FADER("Pitch Fader (CC)"),
    MASTER_VOL("Master Volume (CC)"),
    LOW_GAIN("Low / Bass (CC)"),
    MID_GAIN("Mid / Vocals (CC)"),
    HIGH_GAIN("High / Hats (CC)"),
    PAD_1("Chop Pad 1"),
    PAD_2("Chop Pad 2"),
    PAD_3("Chop Pad 3"),
    PAD_4("Chop Pad 4"),
    PAD_5("Chop Pad 5"),
    PAD_6("Chop Pad 6"),
    PAD_7("Chop Pad 7"),
    PAD_8("Chop Pad 8")
}

data class MidiMessageKey(val isNote: Boolean, val number: Int)

data class MidiUiState(
    val isMidiSupported: Boolean = true,
    val availableDevices: List<String> = emptyList(),
    val connectedDeviceName: String? = null,
    val learningTarget: MidiControlTarget? = null,
    val lastMidiEvent: String = "No MIDI activity",
    val mappings: Map<MidiMessageKey, MidiControlTarget> = defaultMappings()
)

private fun defaultMappings(): Map<MidiMessageKey, MidiControlTarget> = mapOf(
    MidiMessageKey(isNote = true, number = 36) to MidiControlTarget.PAD_1,
    MidiMessageKey(isNote = true, number = 37) to MidiControlTarget.PAD_2,
    MidiMessageKey(isNote = true, number = 38) to MidiControlTarget.PAD_3,
    MidiMessageKey(isNote = true, number = 39) to MidiControlTarget.PAD_4,
    MidiMessageKey(isNote = true, number = 40) to MidiControlTarget.PAD_5,
    MidiMessageKey(isNote = true, number = 41) to MidiControlTarget.PAD_6,
    MidiMessageKey(isNote = true, number = 42) to MidiControlTarget.PAD_7,
    MidiMessageKey(isNote = true, number = 43) to MidiControlTarget.PAD_8,
    MidiMessageKey(isNote = true, number = 48) to MidiControlTarget.PLAY_PAUSE,
    MidiMessageKey(isNote = true, number = 49) to MidiControlTarget.CUE,
    MidiMessageKey(isNote = false, number = 1) to MidiControlTarget.JOG_WHEEL,
    MidiMessageKey(isNote = false, number = 7) to MidiControlTarget.MASTER_VOL,
    MidiMessageKey(isNote = false, number = 14) to MidiControlTarget.PITCH_FADER,
    MidiMessageKey(isNote = false, number = 15) to MidiControlTarget.LOW_GAIN,
    MidiMessageKey(isNote = false, number = 16) to MidiControlTarget.MID_GAIN,
    MidiMessageKey(isNote = false, number = 17) to MidiControlTarget.HIGH_GAIN
)

class MidiControllerManager(
    context: Context,
    private val onControlTriggered: (target: MidiControlTarget, value: Int) -> Unit
) {
    private val midiManager = context.getSystemService(Context.MIDI_SERVICE) as? MidiManager
    private val handler = Handler(Looper.getMainLooper())

    private val _state = MutableStateFlow(MidiUiState(isMidiSupported = midiManager != null))
    val state: StateFlow<MidiUiState> = _state.asStateFlow()

    private var currentDevice: MidiDevice? = null
    private var currentOutputPort: MidiOutputPort? = null
    private val deviceInfos = mutableListOf<MidiDeviceInfo>()

    private val deviceCallback = object : MidiManager.DeviceCallback() {
        override fun onDeviceAdded(device: MidiDeviceInfo) {
            refreshDevices()
            if (currentDevice == null && device.outputPortCount > 0) {
                connectToDevice(device)
            }
        }

        override fun onDeviceRemoved(device: MidiDeviceInfo) {
            refreshDevices()
            if (currentDevice?.info?.id == device.id) {
                disconnectCurrent()
            }
        }
    }

    init {
        midiManager?.let { manager ->
            manager.registerDeviceCallback(deviceCallback, handler)
            refreshDevices()
            deviceInfos.firstOrNull { it.outputPortCount > 0 }?.let { connectToDevice(it) }
        }
    }

    fun refreshDevices() {
        val manager = midiManager ?: return
        @Suppress("DEPRECATION")
        val infos = manager.devices.toList()
        deviceInfos.clear()
        deviceInfos.addAll(infos.filter { it.outputPortCount > 0 })
        val names = deviceInfos.map {
            it.properties.getString(MidiDeviceInfo.PROPERTY_NAME) ?: "MIDI Device ${it.id}"
        }
        _state.value = _state.value.copy(availableDevices = names)
    }

    fun connectDeviceByIndex(index: Int) {
        if (index in deviceInfos.indices) {
            connectToDevice(deviceInfos[index])
        }
    }

    private fun connectToDevice(info: MidiDeviceInfo) {
        val manager = midiManager ?: return
        disconnectCurrent()
        val name = info.properties.getString(MidiDeviceInfo.PROPERTY_NAME) ?: "MIDI Device ${info.id}"
        manager.openDevice(info, { device ->
            if (device != null) {
                currentDevice = device
                val port = device.openOutputPort(0)
                currentOutputPort = port
                port?.connect(midiReceiver)
                _state.value = _state.value.copy(connectedDeviceName = name)
            }
        }, handler)
    }

    fun startMidiLearn(target: MidiControlTarget?) {
        _state.value = _state.value.copy(learningTarget = target)
    }

    private val midiReceiver = object : MidiReceiver() {
        override fun onSend(msg: ByteArray, offset: Int, count: Int, timestamp: Long) {
            if (count < 2) return
            val status = msg[offset].toInt() and 0xFF
            val type = status and 0xF0
            val data1 = msg[offset + 1].toInt() and 0x7F
            val data2 = if (count >= 3) msg[offset + 2].toInt() and 0x7F else 0

            val isNoteOn = (type == 0x90 && data2 > 0)
            val isCC = (type == 0xB0)

            if (!isNoteOn && !isCC) return

            val key = MidiMessageKey(isNote = isNoteOn, number = data1)
            val label = if (isNoteOn) "Note $data1 (vel $data2)" else "CC $data1 (val $data2)"

            val learning = _state.value.learningTarget
            if (learning != null) {
                val updated = _state.value.mappings.toMutableMap()
                updated[key] = learning
                _state.value = _state.value.copy(
                    mappings = updated,
                    learningTarget = null,
                    lastMidiEvent = "Mapped $label -> ${learning.displayName}"
                )
                return
            }

            _state.value = _state.value.copy(lastMidiEvent = label)
            val target = _state.value.mappings[key]
            if (target != null) {
                onControlTriggered(target, data2)
            }
        }
    }

    private fun disconnectCurrent() {
        currentOutputPort?.disconnect(midiReceiver)
        currentOutputPort?.close()
        currentOutputPort = null
        currentDevice?.close()
        currentDevice = null
        _state.value = _state.value.copy(connectedDeviceName = null)
    }

    fun release() {
        disconnectCurrent()
        midiManager?.unregisterDeviceCallback(deviceCallback)
    }
}
