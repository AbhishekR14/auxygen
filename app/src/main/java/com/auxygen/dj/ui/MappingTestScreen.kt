package com.auxygen.dj.ui

import android.app.Application
import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.auxygen.dj.app
import com.auxygen.dj.midi.ControllerMapping
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Checkpoint 1: press anything and see which named control it resolves to (natively). */
class MappingTestViewModel(app: Application) : AndroidViewModel(app) {
    data class Live(val value: Int, val at: Long, val accum: Int)
    data class UiState(
        val mapping: ControllerMapping = ControllerMapping(),
        val live: Map<Int, Live> = emptyMap(),
        val recent: List<String> = emptyList(),
        val unmapped: Int = 0,
    )

    private val store = app.app.mappings

    /** Turn every learned LED (buttons and lights-only) on or off, to check the addresses. */
    /** "learned", "bundled" (starter map) or "none". */
    fun source(): String = store.source

    /** Drops the learned mapping and goes back to the starter map shipped with the app. */
    fun useStarter() = store.reset()

    fun allLeds(on: Boolean) = viewModelScope.launch {
        for (c in store.mapping.value.controls) {
            val l = c.led ?: continue
            val status = (if (l.msg == "note") 0x90 else 0xB0) or (l.channel - 1)
            com.auxygen.dj.engine.EngineBridge.midiSend(status, l.number, if (on) l.on else l.off)
            delay(3)
        }
    }
    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state

    init {
        viewModelScope.launch { store.mapping.collect { m -> _state.update { it.copy(mapping = m, live = emptyMap()) } } }
        viewModelScope.launch {
            app.app.midiHub.events.collect { events ->
                val now = SystemClock.uptimeMillis()
                _state.update { s ->
                    val live = s.live.toMutableMap()
                    val recent = s.recent.toMutableList()
                    var unmapped = s.unmapped
                    for (e in events) {
                        val c = s.mapping.controls.getOrNull(e.control)
                        if (c == null) {
                            unmapped++
                            recent += "UNMAPPED  ${e.msg.hex()}  ${e.msg.describe()}"
                        } else {
                            val rel = c.behaviour.startsWith("relative")
                            live[e.control] = Live(e.value, now, (live[e.control]?.accum ?: 0) + if (rel) e.value else 0)
                            recent += "${c.name} = ${e.value}${if (c.hardware) "  (hardware, ignored)" else ""}"
                        }
                    }
                    s.copy(live = live, recent = recent.takeLast(40), unmapped = unmapped)
                }
            }
        }
    }
}

@Composable
fun MappingTestScreen(vm: MappingTestViewModel) {
    val s by vm.state.collectAsStateWithLifecycle()
    var now by remember { mutableLongStateOf(SystemClock.uptimeMillis()) }
    LaunchedEffect(Unit) { while (true) { now = SystemClock.uptimeMillis(); delay(50) } }

    if (s.mapping.controls.isEmpty()) {
        Text("No mapping yet. Do the MIDI learn tab first.", modifier = Modifier.padding(16.dp))
        return
    }
    // Laid out like the hardware: deck 1 on the left, mixer in the middle, deck 2 on the right.
    val indexed = s.mapping.controls.withIndex().filter { !it.value.isLedOnly }
    Row(Modifier.fillMaxSize()) {
        listOf("deckA" to "Deck 1", "mixer" to "Mixer", "deckB" to "Deck 2").forEach { (section, title) ->
            Column(Modifier.weight(if (section == "mixer") 0.8f else 1f).fillMaxHeight().padding(end = 6.dp)) {
                Text(title, fontSize = 12.sp, color = MaterialTheme.colorScheme.secondary)
                ControlGrid(indexed.filter { it.value.id.startsWith(section) }, s, now)
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(0.8f).fillMaxHeight()) {
            Text("Unmapped messages: ${s.unmapped}", color = if (s.unmapped > 0) Color(0xFFFFB300) else Color.Unspecified, fontSize = 12.sp)
            val src = vm.source()
            Text(
                if (src == "bundled") "Using the starter map (guessed from the MK1, check every control)"
                else "Using your learned map",
                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (src != "bundled") {
                androidx.compose.material3.TextButton(onClick = { vm.useStarter() }) { Text("Use starter map instead", fontSize = 11.sp) }
            }
            val leds = s.mapping.controls.count { it.led != null }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                androidx.compose.material3.OutlinedButton(onClick = { vm.allLeds(true) }) { Text("$leds LEDs on", fontSize = 11.sp) }
                androidx.compose.material3.OutlinedButton(onClick = { vm.allLeds(false) }) { Text("off", fontSize = 11.sp) }
            }
            LazyColumn(Modifier.fillMaxSize().background(Color(0xFF111111)).padding(4.dp), reverseLayout = true) {
                items(s.recent.asReversed()) {
                    Text(it, fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = if (it.startsWith("UNMAPPED")) Color(0xFFFFB300) else Color(0xFFB2FF59))
                }
            }
        }
    }
}

@Composable
private fun ControlGrid(items: List<IndexedValue<com.auxygen.dj.midi.MappedControl>>, s: MappingTestViewModel.UiState, now: Long) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(92.dp),
        modifier = Modifier.fillMaxSize(),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        items(items, key = { it.value.id }) { (i, c) ->
            val l = s.live[i]
            val hot = l != null && now - l.at < 350
            Column(
                Modifier.background(
                    if (hot) MaterialTheme.colorScheme.primary.copy(alpha = 0.55f) else MaterialTheme.colorScheme.surfaceVariant,
                    RoundedCornerShape(6.dp),
                ).padding(4.dp)
            ) {
                Text(c.name.removePrefix("Deck 1 ").removePrefix("Deck 2 "), fontSize = 10.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 12.sp)
                val v = l?.value
                when {
                    c.behaviour.startsWith("relative") -> Text("Σ ${l?.accum ?: 0}", fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                    c.behaviour == "button" -> Text(if ((v ?: 0) > 0) "● down" else "○", fontSize = 11.sp)
                    else -> {
                        val frac = (v ?: 0).toFloat() / c.maxValue.coerceAtLeast(1)
                        Box(Modifier.fillMaxWidth().height(5.dp).background(Color(0xFF333333))) {
                            Box(Modifier.fillMaxWidth(frac.coerceIn(0f, 1f)).height(5.dp).background(Color(0xFF4FC3F7)))
                        }
                        Text("${v ?: "–"}", fontFamily = FontFamily.Monospace, fontSize = 10.sp)
                    }
                }
            }
        }
    }
}
