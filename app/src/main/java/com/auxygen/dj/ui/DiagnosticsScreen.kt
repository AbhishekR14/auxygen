package com.auxygen.dj.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

private val Mono = FontFamily.Monospace

@Composable
fun DiagnosticsScreen(vm: DiagnosticsViewModel) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val tabs = listOf("Audio", "MIDI", "LEDs", "Power", "Report")
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        PrimaryTabRow(selectedTabIndex = tab) {
            tabs.forEachIndexed { i, t -> Tab(selected = tab == i, onClick = { tab = i }, text = { Text(t) }) }
        }
        Column(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp)) {
            when (tab) {
                0 -> AudioTab(vm)
                1 -> MidiTab(vm)
                2 -> LedTab(vm)
                3 -> PowerTab(vm)
                4 -> ReportTab(vm)
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) =
    Text(text, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp, bottom = 4.dp))

@Composable
private fun MonoText(text: String, color: Color = Color.Unspecified, size: Int = 12) =
    Text(text, fontFamily = Mono, fontSize = size.sp, color = color, lineHeight = (size + 3).sp)

// ------------------------------------------------------------------ Audio

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AudioTab(vm: DiagnosticsViewModel) {
    val s by vm.audio.collectAsStateWithLifecycle()
    Row(Modifier.fillMaxSize()) {
        // Left: devices
        Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState())) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionTitle("Output devices (${s.outputs.size})")
                Spacer(Modifier.weight(1f))
                OutlinedButton(onClick = { vm.refreshOutputs() }) { Text("Refresh") }
            }
            s.outputs.forEach { d ->
                val sel = d.id == s.selectedId
                Column(
                    Modifier.fillMaxWidth().padding(vertical = 3.dp)
                        .background(if (sel) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant)
                        .clickable { vm.selectOutput(d.id) }
                        .padding(6.dp)
                ) {
                    MonoText(d.describe(), color = if (d.isInpulse) MaterialTheme.colorScheme.primary else Color.Unspecified, size = 11)
                    if (d.isInpulse) Text("← Inpulse detected", color = MaterialTheme.colorScheme.primary, fontSize = 11.sp)
                }
            }
        }
        Spacer(Modifier.width(12.dp))
        // Right: stream test
        Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState())) {
            SectionTitle("4-channel stream test")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                StreamMode.entries.forEach { m ->
                    FilterChip(selected = s.mode == m, onClick = { vm.setMode(m) }, label = { Text(m.label, fontSize = 12.sp) })
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(checked = s.exclusive, onCheckedChange = vm::setExclusive)
                Text("  Exclusive", fontSize = 13.sp)
                Spacer(Modifier.weight(1f))
                Button(onClick = vm::openStream) { Text(if (s.streamOpen) "Re-open" else "Open stream") }
                Spacer(Modifier.width(6.dp))
                OutlinedButton(onClick = vm::closeStream, enabled = s.streamOpen) { Text("Close") }
            }
            if (s.openResult.isNotEmpty()) MonoText(s.openResult, size = 11)
            s.stats?.takeIf { it.open }?.let { st ->
                val good = st.channelCount >= 4
                MonoText(
                    "channels=${st.channelCount}  hwChannels=${st.hwChannelCount}  rate=${st.sampleRate} (hw ${st.hwSampleRate})\n" +
                        "${st.formatName}  ${if (st.exclusive) "Exclusive" else "Shared"}  ${st.perfModeName}  ${st.apiName}  mmap=${st.mmap}\n" +
                        "burst=${st.framesPerBurst}  buffer=${st.bufferSize}/${st.bufferCapacity}  " +
                        "latency=${st.latencyMillis?.let { "%.1f ms".format(it) } ?: "?"}\n" +
                        "xruns=${st.xruns}  callbacks=${st.callbacks}  device=#${st.deviceId}",
                    color = if (good) Color(0xFF4CAF50) else Color(0xFFFF9800),
                )
                if (!good) Text("Stream has fewer than 4 channels: try the other modes.", color = Color(0xFFFF9800), fontSize = 12.sp)
            }
            if (s.mode == StreamMode.TRACK_INDEX && s.streamOpen) MonoText("AudioTrack underruns=${s.trackUnderruns}")

            SectionTitle("Tones (440 Hz on ch 1–2, 880 Hz on ch 3–4)")
            Text("Start with the MASTER and HEADPHONE knobs low.", fontSize = 12.sp, color = Color(0xFFFF9800))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ToneButton("Tone ch 1–2 (master)", 0b0011, s, vm)
                ToneButton("Tone ch 3–4 (phones)", 0b1100, s, vm)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ToneButton("ch1", 0b0001, s, vm)
                ToneButton("ch2", 0b0010, s, vm)
                ToneButton("ch3", 0b0100, s, vm)
                ToneButton("ch4", 0b1000, s, vm)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Level", fontSize = 12.sp)
                Slider(value = s.level, onValueChange = vm::setLevel, valueRange = 0.01f..0.3f, modifier = Modifier.weight(1f))
                MonoText("%.2f".format(s.level))
            }

            SectionTitle("Second output at the same time (phone speaker / Bluetooth)")
            Text("Tests sending the master to another device while the controller keeps the headphone cue.", fontSize = 12.sp)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                s.outputs.filter { it.isMasterCandidate && !it.isUsb }.forEach { d ->
                    FilterChip(selected = s.secondDeviceId == d.id, onClick = { vm.selectSecondDevice(d.id) }, label = { Text(d.label, fontSize = 12.sp) })
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = vm::togglePhoneStream) { Text(if (s.phoneStreamOpen) "Close second stream" else "Open second stream") }
                if (s.phoneStreamOpen) {
                    Button(onClick = vm::togglePhoneTone) { Text(if (s.phoneTone) "Tone OFF" else "Tone ON (440 Hz)") }
                }
            }
            s.secondStats?.takeIf { it.open }?.let { st ->
                MonoText(
                    "rate=${st.sampleRate}  ${if (st.exclusive) "Exclusive" else "Shared"}  ${st.perfModeName}  burst=${st.framesPerBurst}  " +
                        "latency=${st.latencyMillis?.let { "%.0f ms".format(it) } ?: "?"}  xruns=${st.xruns}",
                    size = 11,
                )
            }
            if (s.phoneResult.isNotEmpty()) MonoText(s.phoneResult, size = 11)
        }
    }
}

@Composable
private fun ToneButton(label: String, mask: Int, s: AudioUiState, vm: DiagnosticsViewModel) {
    val on = s.toneMask == mask
    Button(
        onClick = { vm.toggleTone(mask) },
        enabled = s.streamOpen,
        colors = if (on) ButtonDefaults.buttonColors(containerColor = Color(0xFFE53935)) else ButtonDefaults.buttonColors(),
    ) { Text(if (on) "■ $label" else label, fontSize = 12.sp) }
}

// ------------------------------------------------------------------ MIDI

@Composable
private fun MidiTab(vm: DiagnosticsViewModel) {
    val s by vm.midi.collectAsStateWithLifecycle()
    Row(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).fillMaxHeight()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionTitle("MIDI devices")
                Spacer(Modifier.weight(1f))
                OutlinedButton(onClick = { vm.refreshMidi() }) { Text("Refresh") }
            }
            s.devices.forEach { d ->
                Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    MonoText(d.describe(), size = 11, color = if (d.isInpulse) MaterialTheme.colorScheme.primary else Color.Unspecified)
                }
                Row {
                    if (s.openName == d.name) OutlinedButton(onClick = vm::closeMidi) { Text("Close") }
                    else Button(onClick = { vm.openMidi(d) }) { Text("Open") }
                }
            }
            if (s.devices.isEmpty()) Text("No MIDI devices. Is the controller plugged in?", fontSize = 12.sp)
            MonoText("open: ${s.openName ?: "none"}   received: ${s.received}   dropped: ${s.dropped}", size = 11)
            SectionTitle("Controls seen: ${s.controls.size}")
            LazyColumn(Modifier.weight(1f)) {
                items(s.controls, key = { it.key }) { c ->
                    MonoText("%-24s n=%-4d v=%-5d [%d..%d] %s".format(c.key, c.count, c.lastValue, c.minValue, c.maxValue, c.hint), size = 11)
                }
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1.2f).fillMaxHeight()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionTitle("Live log")
                Spacer(Modifier.weight(1f))
                OutlinedButton(onClick = { vm.setMidiPaused(!s.paused) }) { Text(if (s.paused) "Resume" else "Pause") }
                Spacer(Modifier.width(6.dp))
                OutlinedButton(onClick = vm::clearMidi) { Text("Clear") }
            }
            val listState = rememberLazyListState()
            LaunchedEffect(s.log.size, s.log.lastOrNull()) {
                if (s.log.isNotEmpty() && !s.paused) listState.scrollToItem(s.log.size - 1)
            }
            LazyColumn(Modifier.fillMaxSize().background(Color(0xFF111111)).padding(4.dp), state = listState) {
                items(s.log) { MonoText(it, color = Color(0xFFB2FF59), size = 11) }
            }
        }
    }
}

// ------------------------------------------------------------------ LEDs

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LedTab(vm: DiagnosticsViewModel) {
    val s by vm.led.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        SectionTitle("Send a message to light an LED")
        Text("Hercules controllers usually light a button LED when it receives its own note with value 0x7F.", fontSize = 12.sp)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Channel ${s.channel}", modifier = Modifier.width(90.dp))
            OutlinedButton(onClick = { vm.setLedChannel(s.channel - 1) }) { Text("−") }
            OutlinedButton(onClick = { vm.setLedChannel(s.channel + 1) }) { Text("+") }
            Spacer(Modifier.width(16.dp))
            MonoText("Note 0x%02X (%d)".format(s.note, s.note), size = 14)
            Spacer(Modifier.width(6.dp))
            OutlinedButton(onClick = { vm.setLedNote(s.note - 16) }) { Text("−16") }
            OutlinedButton(onClick = { vm.setLedNote(s.note - 1) }) { Text("−") }
            OutlinedButton(onClick = { vm.setLedNote(s.note + 1) }) { Text("+") }
            OutlinedButton(onClick = { vm.setLedNote(s.note + 16) }) { Text("+16") }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(checked = s.useCc, onCheckedChange = vm::setLedUseCc)
            Text("  Send as CC instead of Note On", fontSize = 13.sp)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Button(onClick = vm::ledOn) { Text("Send 0x7F (on)") }
            OutlinedButton(onClick = vm::ledOff) { Text("Send 0x00 (off)") }
            Button(onClick = vm::toggleSweep) { Text(if (s.sweeping) "Stop sweep" else "Sweep notes from here") }
            if (s.sweeping) Button(onClick = vm::stopSweepHere, colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF43A047))) { Text("That one lit!") }
        }
        if (s.sweeping) MonoText("Sweeping: ch${s.channel} note 0x%02X (%d)".format(s.sweepNote ?: 0, s.sweepNote ?: 0), size = 16, color = Color(0xFFFFEB3B))
        SectionTitle("Brute force")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick = { vm.ledAllOnChannel(true) }) { Text("All 128 on this channel ON") }
            OutlinedButton(onClick = { vm.ledAllOnChannel(false) }) { Text("…OFF") }
            OutlinedButton(onClick = { vm.ledAllChannels(true) }) { Text("Everything, all 16 channels ON") }
            OutlinedButton(onClick = { vm.ledAllChannels(false) }) { Text("…OFF") }
        }
        if (s.lastSent.isNotEmpty()) MonoText("last: ${s.lastSent}")
    }
}

// ------------------------------------------------------------------ Power

@Composable
private fun PowerTab(vm: DiagnosticsViewModel) {
    val p by vm.power.collectAsStateWithLifecycle()
    val events by vm.events.collectAsStateWithLifecycle()
    Row(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState())) {
            SectionTitle("Controller connection")
            p?.let { s ->
                val mins = s.connectedForMs / 60000
                val secs = (s.connectedForMs / 1000) % 60
                Text(
                    if (s.controllerPresent) "Connected  %d:%02d".format(mins, secs) else "NOT CONNECTED",
                    fontSize = 28.sp, fontWeight = FontWeight.Bold,
                    color = when {
                        !s.controllerPresent -> Color(0xFFE53935)
                        s.connectedForMs >= 10 * 60_000 -> Color(0xFF4CAF50)
                        else -> MaterialTheme.colorScheme.onBackground
                    },
                )
                if (s.controllerPresent && s.connectedForMs >= 10 * 60_000) Text("10-minute check passed", color = Color(0xFF4CAF50))
                MonoText(s.description, size = 11)
                MonoText("USB maxPower requested: ${s.maxPowerMa ?: "?"} mA")
                MonoText("Detaches: ${s.detachCount}   Re-attaches: ${s.attachCount}", color = if (s.detachCount > 0) Color(0xFFE53935) else Color.Unspecified)
                MonoText("Battery ${s.batteryPct}%   current ${s.batteryCurrentMa} mA   ${if (s.charging) "charging" else "discharging"}")
                Text(
                    "Android doesn't expose USB bus voltage. A brown-out shows up here as a detach, " +
                        "an audio stream disconnect, or a MIDI device removed event.",
                    fontSize = 11.sp, modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1.3f).fillMaxHeight()) {
            SectionTitle("Event log")
            val listState = rememberLazyListState()
            LaunchedEffect(events.size) { if (events.isNotEmpty()) listState.scrollToItem(events.size - 1) }
            LazyColumn(Modifier.fillMaxSize().background(Color(0xFF111111)).padding(4.dp), state = listState) {
                items(events) { MonoText(it, color = Color(0xFFE0E0E0), size = 11) }
            }
        }
    }
}

// ------------------------------------------------------------------ Report

@Composable
private fun ReportTab(vm: DiagnosticsViewModel) {
    val ctx = LocalContext.current
    var report by rememberSaveable { androidx.compose.runtime.mutableStateOf(vm.buildReport()) }
    Column(Modifier.fillMaxSize()) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Button(onClick = { report = vm.buildReport() }) { Text("Rebuild") }
            Button(onClick = {
                report = vm.buildReport()
                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("Auxygen report", report))
                Toast.makeText(ctx, "Report copied", Toast.LENGTH_SHORT).show()
            }) { Text("Copy to clipboard") }
            OutlinedButton(onClick = {
                report = vm.buildReport()
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, "Auxygen Phase 0 report")
                    putExtra(Intent.EXTRA_TEXT, report)
                }
                ctx.startActivity(Intent.createChooser(send, "Share report"))
            }) { Text("Share…") }
        }
        Text("Paste this report back to Claude after testing.", fontSize = 12.sp, modifier = Modifier.padding(vertical = 4.dp))
        Column(Modifier.fillMaxSize().background(Color(0xFF111111)).padding(6.dp).verticalScroll(rememberScrollState())) {
            MonoText(report, color = Color(0xFFE0E0E0), size = 11)
        }
    }
}
