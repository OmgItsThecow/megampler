package com.deckchop.app

import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Piano
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.deckchop.app.audio.DeckAudioEngine
import com.deckchop.app.audio.DeckState
import com.deckchop.app.midi.MidiControlTarget
import com.deckchop.app.midi.MidiUiState
import com.deckchop.app.ui.*
import java.util.Locale

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                DeckChopApp()
            }
        }
    }
}

@Composable
fun DeckChopApp(vm: DeckViewModel = viewModel()) {
    val context = LocalContext.current
    val deckA by vm.deckAState.collectAsState()
    val deckB by vm.deckBState.collectAsState()
    val crossfader by vm.crossfader.collectAsState()
    val activeMidiDeck by vm.activeMidiDeck.collectAsState()
    val midi by vm.midiState.collectAsState()
    val isLoading by vm.isLoading.collectAsState()
    val statusMessage by vm.statusMessage.collectAsState()

    var selectedDeckTab by remember { mutableIntStateOf(0) } // 0 = Deck A, 1 = Deck B
    var showMidiDialog by remember { mutableStateOf(false) }
    var deckToLoad by remember { mutableIntStateOf(0) }
    var padToExport by remember { mutableStateOf(0 to 0) } // deckIndex to padIndex

    val audioPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            val name = getFileName(context, uri) ?: "Audio Track"
            vm.loadAudioUri(deckToLoad, uri, name)
        }
    }

    val wavExporter = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("audio/wav")
    ) { uri: Uri? ->
        if (uri != null) {
            vm.exportPadWav(padToExport.first, padToExport.second, uri)
        }
    }

    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(CdjBg)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Top Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = "MEGAMPLER CDJ",
                    color = CdjCyan,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.ExtraBold,
                    fontFamily = FontFamily.Monospace
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(RoundedCornerShape(50))
                            .background(if (midi.connectedDeviceName != null) CdjGreen else Color(0xFF4A5370))
                    )
                    Text(
                        text = midi.connectedDeviceName?.let { "MIDI: $it (Deck ${if (activeMidiDeck == 0) "A" else "B"})" }
                            ?: "Modo Táctil + MIDI",
                        color = if (midi.connectedDeviceName != null) CdjGreen else Color(0xFF8B93B0),
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }

            OutlinedButton(
                onClick = { showMidiDialog = true },
                colors = ButtonDefaults.outlinedButtonColors(contentColor = CdjCyan),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Icon(Icons.Default.Piano, contentDescription = "MIDI", modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("MIDI", fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }

        if (isLoading) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = CdjCyan)
        }

        statusMessage?.let { msg ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(CdjPanel, RoundedCornerShape(6.dp))
                    .border(1.dp, CdjOrange, RoundedCornerShape(6.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(msg, color = Color.White, fontSize = 12.sp, modifier = Modifier.weight(1f))
                TextButton(onClick = { vm.clearStatus() }) {
                    Text("OK", color = CdjCyan, fontSize = 11.sp)
                }
            }
        }

        // Crossfader A <-> B (always visible)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(CdjPanel, RoundedCornerShape(8.dp))
                .border(1.dp, CdjBorder, RoundedCornerShape(8.dp))
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("A", color = CdjCyan, fontWeight = FontWeight.ExtraBold, fontFamily = FontFamily.Monospace)
            Slider(
                value = crossfader,
                onValueChange = { vm.setCrossfader(it) },
                valueRange = 0f..1f,
                colors = SliderDefaults.colors(
                    thumbColor = Color.White,
                    activeTrackColor = CdjCyan,
                    inactiveTrackColor = CdjOrange.copy(alpha = 0.65f)
                ),
                modifier = Modifier.weight(1f).height(26.dp)
            )
            Text("B", color = CdjOrange, fontWeight = FontWeight.ExtraBold, fontFamily = FontFamily.Monospace)
        }

        if (isLandscape) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .verticalScroll(rememberScrollState())
                ) {
                    DeckPanel(
                        deckIndex = 0,
                        deck = deckA,
                        engine = vm.deckA,
                        accentColor = CdjCyan,
                        onLoadClick = {
                            deckToLoad = 0
                            audioPicker.launch(arrayOf("audio/*"))
                        },
                        onVolumeChange = { vm.setDeckVolume(0, it) },
                        onExportPad = { padIdx ->
                            padToExport = 0 to padIdx
                            wavExporter.launch("megampler_deckA_pad${padIdx + 1}.wav")
                        }
                    )
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .verticalScroll(rememberScrollState())
                ) {
                    DeckPanel(
                        deckIndex = 1,
                        deck = deckB,
                        engine = vm.deckB,
                        accentColor = CdjOrange,
                        onLoadClick = {
                            deckToLoad = 1
                            audioPicker.launch(arrayOf("audio/*"))
                        },
                        onVolumeChange = { vm.setDeckVolume(1, it) },
                        onExportPad = { padIdx ->
                            padToExport = 1 to padIdx
                            wavExporter.launch("megampler_deckB_pad${padIdx + 1}.wav")
                        }
                    )
                }
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            selectedDeckTab = 0
                            vm.setActiveMidiDeck(0)
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (selectedDeckTab == 0) CdjCyan else Color(0xFF23283B),
                            contentColor = if (selectedDeckTab == 0) Color.Black else Color.White
                        ),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            text = if (deckA.isPlaying) "DECK A ▶" else "DECK A",
                            fontWeight = FontWeight.ExtraBold,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                    Button(
                        onClick = {
                            selectedDeckTab = 1
                            vm.setActiveMidiDeck(1)
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (selectedDeckTab == 1) CdjOrange else Color(0xFF23283B),
                            contentColor = if (selectedDeckTab == 1) Color.Black else Color.White
                        ),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            text = if (deckB.isPlaying) "DECK B ▶" else "DECK B",
                            fontWeight = FontWeight.ExtraBold,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }

                val currentDeck = if (selectedDeckTab == 0) deckA else deckB
                val currentEngine = if (selectedDeckTab == 0) vm.deckA else vm.deckB
                val accentColor = if (selectedDeckTab == 0) CdjCyan else CdjOrange

                DeckPanel(
                    deckIndex = selectedDeckTab,
                    deck = currentDeck,
                    engine = currentEngine,
                    accentColor = accentColor,
                    onLoadClick = {
                        deckToLoad = selectedDeckTab
                        audioPicker.launch(arrayOf("audio/*"))
                    },
                    onVolumeChange = { vm.setDeckVolume(selectedDeckTab, it) },
                    onExportPad = { padIdx ->
                        padToExport = selectedDeckTab to padIdx
                        val deckLetter = if (selectedDeckTab == 0) "A" else "B"
                        wavExporter.launch("megampler_deck${deckLetter}_pad${padIdx + 1}.wav")
                    }
                )
            }
        }
    }

    if (showMidiDialog) {
        MidiConfigDialog(
            midiState = midi,
            activeMidiDeck = activeMidiDeck,
            onSelectMidiDeck = { vm.setActiveMidiDeck(it) },
            onRefresh = { vm.midiManager.refreshDevices() },
            onSelectDevice = { vm.midiManager.connectDeviceByIndex(it) },
            onStartLearn = { vm.midiManager.startMidiLearn(it) },
            onDismiss = {
                vm.midiManager.startMidiLearn(null)
                showMidiDialog = false
            }
        )
    }
}

@Composable
fun DeckPanel(
    deckIndex: Int,
    deck: DeckState,
    engine: DeckAudioEngine,
    accentColor: Color,
    onLoadClick: () -> Unit,
    onVolumeChange: (Float) -> Unit,
    onExportPad: (Int) -> Unit
) {
    var setChopMode by remember { mutableStateOf(false) }
    var selectedPadForSave by remember { mutableIntStateOf(0) }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Track Info & Waveform
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(CdjPanel, RoundedCornerShape(10.dp))
                .border(1.dp, CdjBorder, RoundedCornerShape(10.dp))
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "DECK ${if (deckIndex == 0) "A" else "B"}: ${deck.title}",
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = onLoadClick,
                    colors = ButtonDefaults.buttonColors(containerColor = accentColor, contentColor = Color.Black),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.height(32.dp)
                ) {
                    Icon(Icons.Default.FolderOpen, contentDescription = "Cargar", modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("CARGAR", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }

            WaveformDisplay(
                peaks = deck.waveformPeaks,
                positionSamples = deck.positionSamples,
                totalSamples = deck.totalSamples,
                chops = deck.chops,
                loopEnabled = deck.loopEnabled,
                loopStart = deck.loopStartSample,
                loopEnd = deck.loopEndSample,
                accentColor = accentColor,
                onSeekFraction = { engine.seekToFraction(it) }
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                val curMs = if (deck.sampleRate > 0) (deck.positionSamples.toLong() * 1000L) / deck.sampleRate else 0L
                val pitchPct = ((deck.pitchRate - 1.0f) * 100f)
                Text(formatTime(curMs), color = accentColor, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                Text(
                    text = String.format(Locale.US, "PITCH %+.1f%%", pitchPct),
                    color = CdjOrange,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
                Text(formatTime(deck.durationMs), color = Color.Gray, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
            }
        }

        // CDJ Platter + Touch Transport + Pitch/Vol
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(CdjPanel, RoundedCornerShape(10.dp))
                .border(1.dp, CdjBorder, RoundedCornerShape(10.dp))
                .padding(10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                JogWheel(
                    isPlaying = deck.isPlaying,
                    positionSamples = deck.positionSamples,
                    sampleRate = deck.sampleRate,
                    accentColor = accentColor,
                    onJogScratch = { engine.jogScratch(it) }
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { engine.cue() },
                        colors = ButtonDefaults.buttonColors(containerColor = CdjOrange, contentColor = Color.Black),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)
                    ) {
                        Text("CUE", fontWeight = FontWeight.ExtraBold, fontSize = 13.sp)
                    }
                    Button(
                        onClick = { engine.togglePlayPause() },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (deck.isPlaying) CdjGreen else Color(0xFF2A3147),
                            contentColor = if (deck.isPlaying) Color.Black else Color.White
                        ),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)
                    ) {
                        Text(
                            if (deck.isPlaying) "PAUSE" else "PLAY",
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 13.sp
                        )
                    }
                }
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text("PITCH (±16%)", color = Color.Gray, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                Slider(
                    value = deck.pitchRate,
                    onValueChange = { engine.setPitchRate(it) },
                    valueRange = 0.84f..1.16f,
                    colors = SliderDefaults.colors(thumbColor = CdjOrange, activeTrackColor = CdjOrange)
                )
                TextButton(
                    onClick = { engine.setPitchRate(1.0f) },
                    contentPadding = PaddingValues(0.dp),
                    modifier = Modifier.height(24.dp)
                ) {
                    Text("RESET PITCH", color = CdjOrange, fontSize = 10.sp)
                }

                Text("VOLUMEN DECK", color = Color.Gray, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                Slider(
                    value = deck.masterVolume,
                    onValueChange = onVolumeChange,
                    valueRange = 0f..1f,
                    colors = SliderDefaults.colors(thumbColor = accentColor, activeTrackColor = accentColor)
                )

                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    SmallDeckButton("IN") { engine.setLoopIn() }
                    SmallDeckButton("OUT") { engine.setLoopOut() }
                    SmallDeckButton(
                        text = if (deck.loopEnabled) "LOOP ON" else "LOOP",
                        active = deck.loopEnabled
                    ) { engine.toggleLoop() }
                }
            }
        }

        // 3-Band Stem / Frequency Isolator
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(CdjPanel, RoundedCornerShape(10.dp))
                .border(1.dp, CdjBorder, RoundedCornerShape(10.dp))
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "SEPARADOR DE BANDAS (STEMS)",
                color = accentColor,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                StemBandControl(
                    label = "LOW / BASS",
                    gain = deck.lowGain,
                    isKilled = deck.lowKill,
                    accentColor = accentColor,
                    onGainChange = { engine.setLowGain(it) },
                    onToggleKill = { engine.toggleLowKill() },
                    modifier = Modifier.weight(1f)
                )
                StemBandControl(
                    label = "MID / VOCAL",
                    gain = deck.midGain,
                    isKilled = deck.midKill,
                    accentColor = accentColor,
                    onGainChange = { engine.setMidGain(it) },
                    onToggleKill = { engine.toggleMidKill() },
                    modifier = Modifier.weight(1f)
                )
                StemBandControl(
                    label = "HIGH / HATS",
                    gain = deck.highGain,
                    isKilled = deck.highKill,
                    accentColor = accentColor,
                    onGainChange = { engine.setHighGain(it) },
                    onToggleKill = { engine.toggleHighKill() },
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // Chop Pads + Save Chopped Audio
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(CdjPanel, RoundedCornerShape(10.dp))
                .border(1.dp, CdjBorder, RoundedCornerShape(10.dp))
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "CHOP PADS",
                    color = accentColor,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
                Spacer(Modifier.width(8.dp))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    SmallDeckButton("AUTO =") { engine.autoChopEqual(8) }
                    SmallDeckButton("TRANSIENTS") { engine.autoChopTransients(8) }
                    SmallDeckButton(
                        text = if (deck.gateMode) "SLICE" else "1-SHOT",
                        active = deck.gateMode
                    ) { engine.toggleGateMode() }
                    SmallDeckButton(
                        text = if (setChopMode) "MARCAR: ON" else "MARCAR",
                        active = setChopMode
                    ) { setChopMode = !setChopMode }
                }
            }

            // 2x4 Touch Pads
            for (row in 0 until 2) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    for (col in 0 until 4) {
                        val idx = row * 4 + col
                        val padColor = PadColors[idx % PadColors.size]
                        val isActive = deck.activePadIndex == idx
                        val isSelectedForSave = selectedPadForSave == idx
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(64.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(
                                    if (isActive) padColor.copy(alpha = 0.35f)
                                    else Color(0xFF1A1F30)
                                )
                                .border(
                                    width = if (isActive || isSelectedForSave) 2.dp else 1.dp,
                                    color = if (isActive) padColor else if (isSelectedForSave) padColor else padColor.copy(alpha = 0.55f),
                                    shape = RoundedCornerShape(8.dp)
                                )
                                .clickable {
                                    selectedPadForSave = idx
                                    if (setChopMode) {
                                        engine.setChopAtPlayhead(idx)
                                        setChopMode = false
                                    } else {
                                        engine.triggerPad(idx)
                                    }
                                }
                                .padding(6.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            if (isSelectedForSave) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .size(6.dp)
                                        .clip(RoundedCornerShape(50))
                                        .background(CdjGreen)
                                )
                            }
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    text = "PAD ${idx + 1}",
                                    color = padColor,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    fontFamily = FontFamily.Monospace
                                )
                                if (setChopMode) {
                                    Text("TOCAR AQUÍ", color = Color.White, fontSize = 9.sp)
                                }
                            }
                        }
                    }
                }
            }

            // Dedicated Save Chopped Audio Button
            Button(
                onClick = { onExportPad(selectedPadForSave) },
                enabled = deck.isLoaded,
                colors = ButtonDefaults.buttonColors(
                    containerColor = CdjGreen,
                    contentColor = Color.Black
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.Save, contentDescription = "Guardar", modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "GUARDAR AUDIO CHOPEADO (PAD ${selectedPadForSave + 1} .WAV)",
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 12.sp
                )
            }
        }
    }
}

@Composable
fun SmallDeckButton(
    text: String,
    active: Boolean = false,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        color = if (active) CdjGreen else Color(0xFF23283B),
        contentColor = if (active) Color.Black else Color.White,
        shape = RoundedCornerShape(6.dp)
    ) {
        Text(
            text = text,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
        )
    }
}

@Composable
fun MidiConfigDialog(
    midiState: MidiUiState,
    activeMidiDeck: Int,
    onSelectMidiDeck: (Int) -> Unit,
    onRefresh: () -> Unit,
    onSelectDevice: (Int) -> Unit,
    onStartLearn: (MidiControlTarget) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = CdjPanel,
        title = {
            Text("Controlador MIDI & Learn", color = CdjCyan, fontWeight = FontWeight.Bold)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SmallDeckButton("MIDI -> DECK A", active = activeMidiDeck == 0) { onSelectMidiDeck(0) }
                    SmallDeckButton("MIDI -> DECK B", active = activeMidiDeck == 1) { onSelectMidiDeck(1) }
                }

                Text(
                    text = "Último evento: ${midiState.lastMidiEvent}",
                    color = CdjGreen,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Dispositivos (${midiState.availableDevices.size})", color = Color.White, fontSize = 13.sp)
                    TextButton(onClick = onRefresh) {
                        Text("ACTUALIZAR", color = CdjCyan, fontSize = 11.sp)
                    }
                }

                if (midiState.availableDevices.isEmpty()) {
                    Text("Conecta un controlador MIDI por USB o Bluetooth.", color = Color.Gray, fontSize = 12.sp)
                } else {
                    midiState.availableDevices.forEachIndexed { idx, name ->
                        OutlinedButton(
                            onClick = { onSelectDevice(idx) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(name, color = Color.White, fontSize = 12.sp)
                        }
                    }
                }

                HorizontalDivider(color = CdjBorder)
                Text("Toca una función y mueve un knob/pad en tu MIDI:", color = Color.LightGray, fontSize = 11.sp)

                LazyColumn(modifier = Modifier.height(160.dp)) {
                    items(MidiControlTarget.entries) { target ->
                        val isLearning = midiState.learningTarget == target
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onStartLearn(target) }
                                .background(if (isLearning) CdjCyan.copy(alpha = 0.2f) else Color.Transparent)
                                .padding(vertical = 6.dp, horizontal = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(target.displayName, color = Color.White, fontSize = 12.sp)
                            Text(
                                text = if (isLearning) "ESPERANDO..." else "ASIGNAR",
                                color = if (isLearning) CdjOrange else CdjCyan,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("CERRAR", color = CdjCyan)
            }
        }
    )
}

private fun formatTime(ms: Long): String {
    val totalSec = (ms / 1000).coerceAtLeast(0)
    val min = totalSec / 60
    val sec = totalSec % 60
    return String.format(Locale.US, "%02d:%02d", min, sec)
}

private fun getFileName(context: android.content.Context, uri: Uri): String? {
    context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
        val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (nameIndex >= 0 && cursor.moveToFirst()) {
            return cursor.getString(nameIndex)
        }
    }
    return uri.lastPathSegment
}
