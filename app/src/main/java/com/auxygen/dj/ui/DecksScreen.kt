package com.auxygen.dj.ui

import android.app.Application
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.scale
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.auxygen.dj.app
import com.auxygen.dj.engine.DeckLive
import com.auxygen.dj.engine.DeckSettings
import com.auxygen.dj.engine.EngineState
import com.auxygen.dj.engine.EngineStats
import com.auxygen.dj.engine.LoadedTrack
import com.auxygen.dj.library.TrackEntity
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Everything the Decks screen shows. Plain data, so the screen can be rendered in tests. */
data class DecksUiState(
    val engine: EngineState = EngineState(),
    val loaded: List<LoadedTrack?> = listOf(null, null),
    val loading: List<Float?> = listOf(null, null),
    val stats: EngineStats = EngineStats(),
    val settings: DeckSettings = DeckSettings(),
    val message: String? = null,
    val audioStatus: String = "",
    val pfl: List<Boolean> = listOf(false, false),
    val tracks: List<TrackEntity> = emptyList(),
    val query: String = "",
    val browseIndex: Int = 0,
)

/** What the Decks screen can ask for. */
interface DecksActions {
    fun play(deck: Int)
    fun cue(deck: Int, down: Boolean)
    fun toStart(deck: Int)
    fun eject(deck: Int)
    fun seek(deck: Int, fraction: Double)
    fun togglePfl(deck: Int)
    fun select(index: Int)
    fun load(deck: Int, track: TrackEntity)
    fun setQuery(q: String)
    fun clearMessage()
    fun updateSettings(f: (DeckSettings) -> DeckSettings)
    fun setBufferBursts(bursts: Int)
}

@OptIn(ExperimentalCoroutinesApi::class)
class DecksViewModel(app: Application) : AndroidViewModel(app), DecksActions {
    private val engine = app.app.decks
    private val query = MutableStateFlow("")
    private val tracks: StateFlow<List<TrackEntity>> = query
        .flatMapLatest { q -> app.app.library.tracks(q, "title") }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _ui = MutableStateFlow(DecksUiState())
    val ui: StateFlow<DecksUiState> = _ui

    init {
        viewModelScope.launch { tracks.collect { engine.setBrowseList(it) } }
        viewModelScope.launch {
            // Rebuild on a change in any input. The engine state alone is not enough: StateFlow skips
            // equal values, so with both decks idle it never emits and the track list would never show.
            val inputs: List<Flow<Any?>> = listOf(
                engine.state, engine.loaded, engine.loading, engine.stats, engine.settings,
                engine.message, engine.audioStatus, tracks, query, engine.browseIndex,
            )
            combine(inputs) { build() }.collect { _ui.value = it }
        }
    }

    private fun build() = DecksUiState(
        engine = engine.state.value,
        loaded = engine.loaded.value,
        loading = engine.loading.value,
        stats = engine.stats.value,
        settings = engine.settings.value,
        message = engine.message.value,
        audioStatus = engine.audioStatus.value,
        pfl = engine.state.value.pfl,
        tracks = tracks.value,
        query = query.value,
        browseIndex = engine.browseIndex.value,
    )

    override fun play(deck: Int) { engine.play(deck) }
    override fun cue(deck: Int, down: Boolean) { engine.cue(deck, down) }
    override fun toStart(deck: Int) { engine.toStart(deck) }
    override fun eject(deck: Int) = engine.eject(deck)
    override fun seek(deck: Int, fraction: Double) { engine.seek(deck, fraction) }
    override fun togglePfl(deck: Int) = engine.togglePfl(deck)
    override fun select(index: Int) = engine.select(index)
    override fun load(deck: Int, track: TrackEntity) { engine.load(deck, track) }
    override fun setQuery(q: String) { query.value = q; _ui.value = _ui.value.copy(query = q) }
    override fun clearMessage() = engine.clearMessage()
    override fun updateSettings(f: (DeckSettings) -> DeckSettings) = engine.updateSettings(f)
    override fun setBufferBursts(bursts: Int) = engine.setBufferBursts(bursts)
}

private val DeckColors = listOf(Color(0xFF4FC3F7), Color(0xFFFFB74D))

@Composable
fun DecksScreen(vm: DecksViewModel) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    DecksContent(ui, vm)
}

@Composable
fun DecksContent(ui: DecksUiState, a: DecksActions, initialSettingsOpen: Boolean = false) {
    val st = ui.engine
    val loaded = ui.loaded
    val loading = ui.loading
    val stats = ui.stats
    val settings = ui.settings
    var showSettings by rememberSaveable { mutableStateOf(initialSettingsOpen) }

    Column(Modifier.fillMaxSize()) {
        ui.message?.let { m ->
            Row(
                Modifier.fillMaxWidth().background(Color(0xFF5D4037), RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(m, fontSize = 12.sp, modifier = Modifier.weight(1f))
                TextButton(onClick = { a.clearMessage() }) { Text("OK", fontSize = 12.sp) }
            }
        }
        Row(Modifier.fillMaxWidth().weight(0.55f)) {
            DeckPanel(0, st.decks[0], loaded[0], loading[0], settings, a, Modifier.weight(1f))
            MixerPanel(ui, a, onSettings = { showSettings = true }, modifier = Modifier.width(132.dp).fillMaxHeight())
            DeckPanel(1, st.decks[1], loaded[1], loading[1], settings, a, Modifier.weight(1f))
        }
        LibraryBrowser(ui, a, Modifier.weight(0.45f))
    }
    if (showSettings) SettingsDialog(settings, a, onDismiss = { showSettings = false })
}

// ---------------------------------------------------------------------------------------- deck

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DeckPanel(
    d: Int, s: DeckLive, track: LoadedTrack?, progress: Float?, settings: DeckSettings, a: DecksActions, modifier: Modifier,
) {
    val color = DeckColors[d]
    Column(
        modifier.fillMaxHeight().padding(2.dp).border(1.dp, color.copy(alpha = 0.4f), RoundedCornerShape(6.dp)).padding(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${d + 1}", color = color, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            Spacer(Modifier.width(6.dp))
            Column(Modifier.weight(1f)) {
                Text(track?.track?.title ?: "Empty deck", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("deck$d.title"))
                Text(track?.track?.artist?.ifBlank { "—" } ?: "Load a track with LOAD or the list below", fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(timeText(s.seconds) + "  −" + timeText(max(0.0, s.durationSeconds - s.seconds)),
                    fontFamily = FontFamily.Monospace, fontSize = 12.sp, modifier = Modifier.testTag("deck$d.time"))
                val pct = (s.tempoRate - 1f) * 100f
                Text(
                    "%+.2f%%".format(pct) + "  ±${(settings.tempoRange[d] * 100).toInt()}" +
                        (if (settings.keyLock[d]) "  🔒" else "") + (if (settings.vinyl[d]) "  ◎" else ""),
                    fontFamily = FontFamily.Monospace, fontSize = 11.sp,
                    color = if (abs(pct) < 0.005f) MaterialTheme.colorScheme.onSurfaceVariant else color,
                )
            }
        }
        if (progress != null) LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().height(3.dp))
        ScrollingWave(s, track, color, Modifier.fillMaxWidth().weight(1f).padding(vertical = 2.dp))
        Overview(s, track, color, Modifier.fillMaxWidth().height(18.dp)) { f -> a.seek(d, f) }
        Spacer(Modifier.height(3.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            PadButton("CUE", s.previewing || (track != null && !s.playing && abs(s.pos - s.cue) < 1.0), Color(0xFFFFA000),
                Modifier.weight(1f).testTag("deck$d.cue").pointerInput(d) {
                    detectTapGestures(onPress = {
                        a.cue(d, true)
                        tryAwaitRelease()
                        a.cue(d, false)
                    })
                })
            PadButton(if (s.playing) "❚❚" else "▶", s.playing, Color(0xFF43A047), Modifier.weight(1f).testTag("deck$d.play").clickable { a.play(d) })
            PadButton("⏮", false, Color.Gray, Modifier.weight(0.6f).testTag("deck$d.start").combinedClickable(
                onClick = { a.toStart(d) },
                onLongClick = { a.eject(d) },
            ))
            PeakMeter(s.peak, Modifier.width(8.dp).height(30.dp))
        }
    }
}

@Composable
private fun PadButton(label: String, lit: Boolean, color: Color, modifier: Modifier) {
    Box(
        modifier.height(34.dp)
            .background(if (lit) color else color.copy(alpha = 0.18f), RoundedCornerShape(6.dp))
            .border(1.dp, color, RoundedCornerShape(6.dp)),
        contentAlignment = Alignment.Center,
    ) { Text(label, fontWeight = FontWeight.Bold, fontSize = 14.sp, color = if (lit) Color.Black else Color.White) }
}

/** ±4 s around the playhead, playhead in the middle. Bass-heavy bins are drawn redder. */
@Composable
private fun ScrollingWave(s: DeckLive, track: LoadedTrack?, color: Color, modifier: Modifier) {
    Canvas(modifier.background(Color(0xFF101418), RoundedCornerShape(4.dp))) {
        val w = size.width
        val h = size.height
        val mid = h / 2f
        val center = w / 2f
        if (track != null && track.wave.isNotEmpty() && track.sampleRate > 0) {
            val framesPerPx = 8.0 * track.sampleRate / w
            val bins = track.wave.size / 2
            val wave = track.wave
            var x = 0
            while (x < w.toInt()) {
                val f0 = s.pos + (x - center) * framesPerPx
                val b0 = (f0 / LoadedTrack.WAVE_BIN).toInt()
                val b1 = max(b0 + 1, ((f0 + framesPerPx) / LoadedTrack.WAVE_BIN).toInt())
                var peak = 0
                var low = 0
                var b = max(0, b0)
                while (b < min(bins, b1)) {
                    val p = wave[2 * b].toInt() and 0xFF
                    if (p > peak) { peak = p; low = wave[2 * b + 1].toInt() and 0xFF }
                    b++
                }
                if (peak > 0) {
                    val amp = peak / 255f * mid * 0.95f
                    val bass = if (peak > 0) low.toFloat() / peak else 0f
                    val c = lerp(color, Color(0xFFE53935), bass.coerceIn(0f, 1f))
                    drawLine(if (x < center) c.copy(alpha = 0.55f) else c, Offset(x.toFloat(), mid - amp), Offset(x.toFloat(), mid + amp), 1f)
                }
                x++
            }
            // cue marker
            val cueX = center + ((s.cue - s.pos) / framesPerPx).toFloat()
            if (cueX in 0f..w) drawLine(Color(0xFFFFA000), Offset(cueX, 0f), Offset(cueX, h), 2f)
        }
        drawLine(Color.White, Offset(center, 0f), Offset(center, h), 2f)
    }
}

@Composable
private fun Overview(s: DeckLive, track: LoadedTrack?, color: Color, modifier: Modifier, onSeek: (Double) -> Unit) {
    val columns = remember(track?.id) { track?.let { overviewColumns(it.wave, 400) } }
    Canvas(
        modifier.background(Color(0xFF101418), RoundedCornerShape(3.dp))
            .pointerInput(track?.id) { detectTapGestures { o -> if (track != null) onSeek((o.x / size.width).toDouble().coerceIn(0.0, 1.0)) } },
    ) {
        val w = size.width
        val h = size.height
        columns?.let { cols ->
            val step = w / cols.size
            cols.forEachIndexed { i, v ->
                val a = v * h / 2f
                drawLine(color.copy(alpha = 0.7f), Offset(i * step, h / 2f - a), Offset(i * step, h / 2f + a), max(1f, step))
            }
        }
        if (s.frames > 0) {
            val cx = (s.cue / s.frames * w).toFloat()
            drawLine(Color(0xFFFFA000), Offset(cx, 0f), Offset(cx, h), 2f)
            val px = (s.pos / s.frames * w).toFloat()
            drawLine(Color.White, Offset(px, 0f), Offset(px, h), 2f)
        }
    }
}

private fun overviewColumns(wave: ByteArray, n: Int): FloatArray {
    val bins = wave.size / 2
    val out = FloatArray(n)
    if (bins == 0) return out
    for (c in 0 until n) {
        val a = (c.toLong() * bins / n).toInt()
        val b = max(a + 1, ((c + 1).toLong() * bins / n).toInt())
        var p = 0
        for (i in a until min(b, bins)) p = max(p, wave[2 * i].toInt() and 0xFF)
        out[c] = p / 255f
    }
    return out
}

@Composable
private fun PeakMeter(peak: Float, modifier: Modifier) {
    // Simple fall-off so short peaks stay visible between 30 Hz updates.
    var shown by remember { mutableStateOf(0f) }
    shown = max(peak, shown * 0.85f)
    Canvas(modifier.background(Color(0xFF202020))) {
        val h = size.height
        val v = shown.coerceIn(0f, 1f)
        val c = when {
            v > 0.94f -> Color(0xFFE53935)
            v > 0.7f -> Color(0xFFFDD835)
            else -> Color(0xFF43A047)
        }
        drawRect(c, topLeft = Offset(0f, h * (1 - v)), size = androidx.compose.ui.geometry.Size(size.width, h * v))
    }
}

private fun timeText(sec: Double): String {
    val s = max(0.0, sec)
    val m = (s / 60).toInt()
    return "%d:%04.1f".format(m, s - m * 60)
}

// ---------------------------------------------------------------------------------------- mixer

@Composable
private fun MixerPanel(ui: DecksUiState, a: DecksActions, onSettings: () -> Unit, modifier: Modifier) {
    val stats = ui.stats
    val limiter = ui.engine.limiterGain
    Column(modifier.padding(horizontal = 4.dp, vertical = 2.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                PeakMeter(ui.engine.masterPeak, Modifier.width(10.dp).height(56.dp))
                Text("MST", fontSize = 9.sp)
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                PeakMeter(ui.engine.cuePeak, Modifier.width(10.dp).height(56.dp))
                Text("🎧", fontSize = 9.sp)
            }
            Column {
                for (d in 0..1) {
                    val on = ui.pfl[d]
                    Text(
                        "🎧${d + 1}", fontSize = 12.sp,
                        modifier = Modifier.padding(vertical = 2.dp)
                            .background(if (on) DeckColors[d] else Color.Transparent, RoundedCornerShape(4.dp))
                            .border(1.dp, DeckColors[d], RoundedCornerShape(4.dp))
                            .clickable { a.togglePfl(d) }.padding(horizontal = 6.dp, vertical = 2.dp),
                        color = if (on) Color.Black else Color.White,
                    )
                }
            }
        }
        if (limiter < 0.98f) Text("LIMIT −%.1f dB".format(-20 * kotlin.math.log10(limiter.coerceAtLeast(0.01f))), fontSize = 9.sp, color = Color(0xFFE53935))
        Spacer(Modifier.height(2.dp))
        val xr = stats.mainXruns + stats.spkXruns
        Text(
            "xruns $xr" + (if (stats.spkUnderruns > 0) " · ring ${stats.spkUnderruns}" else ""),
            fontSize = 10.sp, color = if (xr > 0) Color(0xFFE53935) else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val rate = if (stats.mainOpen) stats.mainRate else stats.spkRate
        Text(
            "${rate / 1000.0} kHz · ${stats.mainLatencyMs?.let { "%.0f ms".format(it) } ?: "—"}" +
                (if (stats.mainOpen && stats.mainMmap) " ⚡" else ""),
            fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val burstUs = if (rate > 0 && stats.mainBurst > 0) stats.mainBurst * 1_000_000L / rate else 0
        Text(
            "cpu ${stats.callbackMaxUs} µs" + (if (burstUs > 0) " / ${burstUs}" else ""),
            fontSize = 10.sp, color = if (burstUs > 0 && stats.callbackMaxUs > burstUs / 2) Color(0xFFFDD835) else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(ui.audioStatus, fontSize = 9.sp, lineHeight = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 4,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
        Spacer(Modifier.weight(1f))
        TextButton(onClick = onSettings) { Text("⚙ Settings", fontSize = 12.sp) }
    }
}

// ---------------------------------------------------------------------------------------- library

@Composable
private fun LibraryBrowser(ui: DecksUiState, a: DecksActions, modifier: Modifier) {
    val tracks = ui.tracks
    val sel = ui.browseIndex
    val list = rememberLazyListState()
    LaunchedEffect(sel, tracks.size) {
        if (tracks.isNotEmpty()) {
            val visible = list.layoutInfo.visibleItemsInfo
            if (visible.isEmpty() || sel < visible.first().index + 1 || sel > visible.last().index - 1) {
                list.animateScrollToItem(max(0, sel - 2))
            }
        }
    }
    Column(modifier.padding(top = 2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // A plain text field: the Material one needs 56 dp and clips its text when squeezed.
            BasicTextField(
                value = ui.query, onValueChange = { a.setQuery(it) }, singleLine = true,
                textStyle = TextStyle(color = MaterialTheme.colorScheme.onSurface, fontSize = 13.sp),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                modifier = Modifier.weight(1f)
                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(6.dp))
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                decorationBox = { inner ->
                    Box {
                        if (ui.query.isEmpty()) {
                            Text("Search title, artist, album", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        inner()
                    }
                },
            )
            Text(
                "  ${tracks.size} tracks · BROWSER scrolls, push loads a free deck, LOAD 1/2 load a deck",
                fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1.2f),
            )
        }
        if (tracks.isEmpty()) {
            Text("No tracks yet: add a folder in the Library tab.", fontSize = 12.sp, modifier = Modifier.padding(8.dp))
        }
        LazyColumn(state = list, modifier = Modifier.fillMaxSize().testTag("decks.list")) {
            itemsIndexed(tracks, key = { _, t -> t.uri }) { i, t ->
                val selected = i == sel
                Row(
                    Modifier.fillMaxWidth().testTag("track.$i")
                        .background(if (selected) Color(0xFF263238) else Color.Transparent)
                        .clickable { a.select(i) }
                        .padding(horizontal = 4.dp, vertical = 1.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LoadChip("◀ 1", DeckColors[0], "track.$i.load0") { a.select(i); a.load(0, t) }
                    Spacer(Modifier.width(6.dp))
                    Text(t.title, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
                    Text(t.artist, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(0.7f),
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(timeText(t.durationMs / 1000.0).substringBefore('.'), fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                    Spacer(Modifier.width(6.dp))
                    LoadChip("2 ▶", DeckColors[1], "track.$i.load1") { a.select(i); a.load(1, t) }
                }
            }
        }
    }
}

@Composable
private fun LoadChip(label: String, color: Color, tag: String, onClick: () -> Unit) =
    Text(label, fontSize = 11.sp, color = color, modifier = Modifier.testTag(tag).border(1.dp, color, RoundedCornerShape(4.dp))
        .clickable(onClick = onClick).padding(horizontal = 6.dp, vertical = 1.dp))

// ---------------------------------------------------------------------------------------- settings

@Composable
private fun SettingsDialog(s: DeckSettings, e: DecksActions, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
        title = { Text("Deck settings") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                for (d in 0..1) {
                    Text("Deck ${d + 1}", fontWeight = FontWeight.Bold, color = DeckColors[d])
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Tempo range", Modifier.weight(1f))
                        for (r in listOf(0.08f, 0.16f, 0.50f)) {
                            TextButton(onClick = { e.updateSettings { it.copy(tempoRange = it.tempoRange.toMutableList().also { l -> l[d] = r }) } }) {
                                Text("±${(r * 100).toInt()}%", fontWeight = if (s.tempoRange[d] == r) FontWeight.Bold else FontWeight.Normal,
                                    color = if (s.tempoRange[d] == r) DeckColors[d] else Color.Gray)
                            }
                        }
                    }
                    SwitchRow("Key lock (tempo changes keep the pitch)", s.keyLock[d]) { on ->
                        e.updateSettings { it.copy(keyLock = it.keyLock.toMutableList().also { l -> l[d] = on }) }
                    }
                    SwitchRow("Vinyl mode (touching the jog top scratches)", s.vinyl[d]) { on ->
                        e.updateSettings { it.copy(vinyl = it.vinyl.toMutableList().also { l -> l[d] = on }) }
                    }
                }
                Text("Controller", fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp))
                SwitchRow("TEMPO fader: push away from you (up) = faster", s.tempoUpIsFaster) { on -> e.updateSettings { it.copy(tempoUpIsFaster = on) } }
                SwitchRow("Sharp crossfader (scratch curve)", s.sharpCrossfader) { on -> e.updateSettings { it.copy(sharpCrossfader = on) } }
                Text("Headphones: cue ◀ ${(s.cueMix * 100).toInt()}% master ▶", fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
                Slider(value = s.cueMix, onValueChange = { v -> e.updateSettings { it.copy(cueMix = v) } })
                Text("Headphone delay when master is on Bluetooth/phone: ${s.cueOffsetMs.toInt()} ms extra", fontSize = 13.sp)
                Slider(value = s.cueOffsetMs, valueRange = -150f..300f, onValueChange = { v -> e.updateSettings { it.copy(cueOffsetMs = v) } })
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Audio buffer", Modifier.weight(1f))
                    for ((b, label) in listOf(1 to "Low", 2 to "Normal", 4 to "Safe")) {
                        TextButton(onClick = { e.setBufferBursts(b) }) {
                            Text(label, fontWeight = if (s.bufferBursts == b) FontWeight.Bold else FontWeight.Normal,
                                color = if (s.bufferBursts == b) MaterialTheme.colorScheme.primary else Color.Gray)
                        }
                    }
                }
                Text(
                    "Tips: hold SHIFT + turn the jog to search. Long-press ⏮ to eject. " +
                        "If the TEMPO fader goes the wrong way, flip the switch above.",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp),
                )
            }
        },
    )
}

@Composable
private fun SwitchRow(label: String, on: Boolean, onChange: (Boolean) -> Unit) {
    // The whole row toggles, not just the small switch.
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp).toggleable(value = on, role = Role.Switch, onValueChange = onChange),
    ) {
        Text(label, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Switch(checked = on, onCheckedChange = null, modifier = Modifier.scale(0.8f))
    }
}
