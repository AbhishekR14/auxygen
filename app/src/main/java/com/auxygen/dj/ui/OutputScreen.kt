package com.auxygen.dj.ui

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.auxygen.dj.DiagLog
import com.auxygen.dj.app
import com.auxygen.dj.audio.OutputDevice
import com.auxygen.dj.audio.OutputSettings
import com.auxygen.dj.engine.EngineBridge
import com.auxygen.dj.engine.StreamStats
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Pick the speaker (master) output: the controller's RCA, the phone speaker or any
 * Bluetooth device the phone is connected to. Phase 2's engine follows this choice;
 * for now the test buttons play a tone so you can check each route.
 */
class OutputViewModel(app: Application) : AndroidViewModel(app) {
    data class UiState(
        val outputs: List<OutputDevice> = emptyList(),
        val master: OutputSettings.Choice = OutputSettings.Choice(OutputSettings.Kind.CONTROLLER),
        val testing: String? = null,      // "master" | "phones"
        val result: String = "",
        val masterLatencyMs: Double? = null,
        val cueLatencyMs: Double? = null,
    )

    private val finder = app.app.audioDevices
    private val settings = app.app.outputs
    private val _state = MutableStateFlow(UiState(master = settings.master.value))
    val state: StateFlow<UiState> = _state
    private val onDevices: () -> Unit = { refresh() }

    init {
        refresh()
        finder.watch(onDevices)
        viewModelScope.launch {
            while (isActive) {
                if (_state.value.testing != null) {
                    val usb = EngineBridge.streamStats(EngineBridge.SLOT_USB)
                    val other = EngineBridge.streamStats(EngineBridge.SLOT_PHONE)
                    val masterOnUsb = _state.value.master.kind == OutputSettings.Kind.CONTROLLER
                    _state.update {
                        it.copy(
                            masterLatencyMs = (if (masterOnUsb) usb else other).takeIf { s -> s.open }?.latencyMillis,
                            cueLatencyMs = usb.takeIf { s -> s.open }?.latencyMillis,
                        )
                    }
                }
                delay(500)
            }
        }
    }

    fun refresh() = _state.update { it.copy(outputs = finder.outputs().filter { d -> d.isMasterCandidate }) }

    fun choose(d: OutputDevice) {
        stopTest()
        settings.setMaster(OutputSettings.Choice.of(d))
        _state.update { it.copy(master = settings.master.value) }
        DiagLog.log("Master output set to: ${d.label}")
    }

    private fun controller(): OutputDevice? = _state.value.outputs.firstOrNull { it.isInpulse }

    private fun openUsb(): Int {
        val c = controller() ?: return -1
        val rates = (c.sampleRates + listOf(44100, 48000)).distinct()
        for (r in rates) {
            if (EngineBridge.openStream(EngineBridge.SLOT_USB, c.id, EngineBridge.ChannelRequest.COUNT_4, r, true) == 0) return 0
        }
        return -2
    }

    /** Plays 440 Hz on the chosen speaker output. */
    fun testMaster() {
        stopTones()
        holdEngine()
        val target = settings.resolve(_state.value.outputs)
        if (target == null) {
            _state.update { it.copy(result = "The chosen output isn't connected right now.") }
            return
        }
        val r = if (target.isInpulse) {
            openUsb().also { if (it == 0) { EngineBridge.setLevel(EngineBridge.SLOT_USB, 0.1f); EngineBridge.setToneMask(EngineBridge.SLOT_USB, 0b0011) } }
        } else {
            EngineBridge.openStream(EngineBridge.SLOT_PHONE, target.id, EngineBridge.ChannelRequest.STEREO, 0, false)
                .also { if (it == 0) { EngineBridge.setLevel(EngineBridge.SLOT_PHONE, 0.1f); EngineBridge.setToneMask(EngineBridge.SLOT_PHONE, 0b0011) } }
        }
        _state.update { it.copy(testing = if (r == 0) "master" else null, result = "Speaker test on ${target.label}: ${StreamStats.resultName(r)}") }
    }

    /** Plays 880 Hz on the controller's headphone channels (3–4). */
    fun testPhones() {
        stopTones()
        holdEngine()
        val r = openUsb()
        if (r == 0) { EngineBridge.setLevel(EngineBridge.SLOT_USB, 0.1f); EngineBridge.setToneMask(EngineBridge.SLOT_USB, 0b1100) }
        _state.update { it.copy(testing = if (r == 0) "phones" else null, result = if (r == -1) "Controller not connected" else "Headphone test: ${StreamStats.resultName(r)}") }
    }

    // The DJ engine owns the sound cards; the tone tests borrow them and give them back.
    private var holding = false
    private fun holdEngine() { if (!holding) { holding = true; getApplication<Application>().app.decks.hold() } }

    fun stopTest() {
        stopTones()
        if (holding) { holding = false; getApplication<Application>().app.decks.release() }
    }

    private fun stopTones() {
        EngineBridge.setToneMask(EngineBridge.SLOT_USB, 0)
        EngineBridge.setToneMask(EngineBridge.SLOT_PHONE, 0)
        EngineBridge.closeStream(EngineBridge.SLOT_USB)
        EngineBridge.closeStream(EngineBridge.SLOT_PHONE)
        _state.update { it.copy(testing = null, masterLatencyMs = null, cueLatencyMs = null) }
    }

    override fun onCleared() {
        stopTest()
        finder.unwatch(onDevices)
    }
}

@Composable
fun OutputScreen(vm: OutputViewModel) {
    val s by vm.state.collectAsStateWithLifecycle()
    DisposableEffect(Unit) {
        vm.refresh()
        onDispose { vm.stopTest() }
    }
    Row(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState())) {
            Text("Speakers (master mix) play through", fontWeight = FontWeight.Bold, fontSize = 16.sp)
            Text("Bluetooth devices connected to the phone show up here automatically.", fontSize = 12.sp, color = Color.Gray)
            Spacer(Modifier.padding(top = 6.dp))
            s.outputs.forEach { d ->
                val selected = s.master.matches(d)
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 3.dp)
                        .background(if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(8.dp))
                        .clickable { vm.choose(d) }.padding(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = selected, onClick = { vm.choose(d) })
                    Column {
                        Text(d.label, fontWeight = FontWeight.Bold)
                        Text(
                            when {
                                d.isInpulse -> "RCA outputs on the back of the Inpulse (channels 1–2)"
                                d.isBuiltinSpeaker -> "The phone's own speaker"
                                d.isBluetooth -> "Bluetooth adds delay (often 150–300 ms)"
                                else -> d.typeName
                            },
                            fontSize = 12.sp, color = Color.Gray,
                        )
                    }
                }
            }
            if (s.outputs.none { s.master.matches(it) }) {
                Text("Your saved choice (${s.master.kind.name.lowercase()} ${s.master.name}) isn't connected right now.", color = Color(0xFFFFB300), fontSize = 12.sp)
            }
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState())) {
            Text("Headphones (cue) play through", fontWeight = FontWeight.Bold, fontSize = 16.sp)
            Text("The controller's headphone jack (channels 3–4).", fontSize = 13.sp)
            Spacer(Modifier.padding(top = 12.dp))
            Text("Test (turn the volume down first)", fontWeight = FontWeight.Bold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { if (s.testing == "master") vm.stopTest() else vm.testMaster() },
                    colors = if (s.testing == "master") ButtonDefaults.buttonColors(containerColor = Color(0xFFE53935)) else ButtonDefaults.buttonColors(),
                ) { Text(if (s.testing == "master") "■ Stop" else "Speaker tone (440 Hz)") }
                Button(
                    onClick = { if (s.testing == "phones") vm.stopTest() else vm.testPhones() },
                    colors = if (s.testing == "phones") ButtonDefaults.buttonColors(containerColor = Color(0xFFE53935)) else ButtonDefaults.buttonColors(),
                ) { Text(if (s.testing == "phones") "■ Stop" else "Headphone tone (880 Hz)") }
            }
            if (s.result.isNotEmpty()) Text(s.result, fontSize = 12.sp)
            s.masterLatencyMs?.let { Text("Speaker output latency: %.0f ms".format(it), fontSize = 12.sp) }
            s.cueLatencyMs?.let { Text("Headphone output latency: %.0f ms".format(it), fontSize = 12.sp) }
            Spacer(Modifier.padding(top = 12.dp))
            Text(
                "When the speakers are on Bluetooth they lag behind the headphones. From Phase 2 the app " +
                    "delays the headphone cue by the same amount, so beats line up in your ears and on the speaker.",
                fontSize = 12.sp, color = Color.Gray,
            )
        }
    }
}
