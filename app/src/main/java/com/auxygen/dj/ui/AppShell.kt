package com.auxygen.dj.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.auxygen.dj.app

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AppShell() {
    var showDiagnostics by rememberSaveable { mutableStateOf(false) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val tabs = listOf("Decks", "Library", "Spotify", "Output", "MIDI learn", "Mapping test")

    // ViewModels live as long as the activity, so switching tabs keeps their state.
    val decks: DecksViewModel = viewModel()
    val diagnostics: DiagnosticsViewModel = viewModel()
    val library: LibraryViewModel = viewModel()
    val output: OutputViewModel = viewModel()
    val learn: MidiLearnViewModel = viewModel()
    val mapTest: MappingTestViewModel = viewModel()
    val spotify: SpotifyViewModel = viewModel()

    BackHandler(enabled = showDiagnostics) { showDiagnostics = false }

    // Diagnostics opens its own test streams on the sound cards: the engine steps aside meanwhile.
    val ctx = LocalContext.current
    DisposableEffect(showDiagnostics) {
        val held = showDiagnostics  // capture: onDispose must see the value this effect started with
        if (held) ctx.app.decks.hold()
        onDispose { if (held) ctx.app.decks.release() }
    }

    Column(Modifier.fillMaxSize()) {
        // ------------- top bar
        Row(
            Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                if (showDiagnostics) "Auxygen · Diagnostics" else "Auxygen",
                fontWeight = FontWeight.Bold, fontSize = 18.sp,
                // Hidden diagnostics: long-press the title (plan §4).
                modifier = Modifier.combinedClickable(onClick = {}, onLongClick = { showDiagnostics = !showDiagnostics }),
            )
            if (showDiagnostics) TextButton(onClick = { showDiagnostics = false }) { Text("Close") }
            Spacer(Modifier.weight(1f))
            SpotifyChip()
            ControllerChip()
            Spacer(Modifier.width(8.dp))
            PowerChip()
        }
        if (showDiagnostics) {
            DiagnosticsScreen(diagnostics)
        } else {
            PrimaryTabRow(selectedTabIndex = tab) {
                tabs.forEachIndexed { i, t -> Tab(selected = tab == i, onClick = { tab = i }, text = { Text(t) }) }
            }
            Column(Modifier.fillMaxSize().padding(horizontal = if (tab == 0) 4.dp else 12.dp, vertical = if (tab == 0) 2.dp else 8.dp)) {
                when (tab) {
                    0 -> DecksScreen(decks)
                    1 -> LibraryScreen(library)
                    2 -> SpotifyScreen(spotify)
                    3 -> OutputScreen(output)
                    4 -> MidiLearnScreen(learn)
                    5 -> MappingTestScreen(mapTest)
                }
            }
        }
    }
}

/** Shown while the controller drives Spotify instead of the decks. */
@Composable
private fun SpotifyChip() {
    val ctx = LocalContext.current
    val s by ctx.app.spotify.state.collectAsStateWithLifecycle()
    if (!s.remoteMode) return
    Chip("♫ Spotify remote", Color(0xFF1DB954))
    Spacer(Modifier.width(8.dp))
}

@Composable
private fun ControllerChip() {
    val ctx = LocalContext.current
    val open by ctx.app.controller.openFlow.collectAsStateWithLifecycle()
    Chip(if (open != null) "● Inpulse" else "○ No controller", if (open != null) Color(0xFF2E7D32) else Color(0xFF616161))
}

/** Battery level and the current flowing out of the phone (the controller is bus-powered). */
@Composable
private fun PowerChip() {
    val ctx = LocalContext.current
    val p by ctx.app.usbPower.state.collectAsStateWithLifecycle()
    val s = p ?: return
    if (s.batteryPct !in 0..100) return  // not reported (some phones, and JVM tests)
    val drawMa = -s.batteryCurrentMa
    val text = when {
        s.batteryCurrentMa == Int.MIN_VALUE -> "🔋 ${s.batteryPct}%"
        s.charging -> "🔋 ${s.batteryPct}% · charging ${s.batteryCurrentMa} mA"
        else -> "🔋 ${s.batteryPct}% · −$drawMa mA"
    }
    val color = when {
        s.batteryPct <= 15 -> Color(0xFFC62828)
        s.batteryPct <= 30 -> Color(0xFFEF6C00)
        else -> Color(0xFF37474F)
    }
    Chip(text, color)
}

@Composable
private fun Chip(text: String, color: Color) =
    Text(
        text, fontSize = 12.sp, color = Color.White,
        modifier = Modifier.background(color, RoundedCornerShape(12.dp)).padding(horizontal = 10.dp, vertical = 3.dp),
    )
