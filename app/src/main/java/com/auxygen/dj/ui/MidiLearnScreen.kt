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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import com.auxygen.dj.midi.Gesture

private val Green = Color(0xFF4CAF50)
private val Amber = Color(0xFFFFB300)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MidiLearnScreen(vm: MidiLearnViewModel) {
    val s by vm.state.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    var confirmReset by remember { mutableStateOf(false) }
    DisposableEffect(Unit) {
        vm.setActive(true)
        onDispose { vm.setActive(false) }
    }

    Row(Modifier.fillMaxSize()) {
        // ---------------- left: checklist
        Column(Modifier.weight(0.85f).fillMaxHeight()) {
            Text("${s.doneCount} / ${s.steps.size} learned · ${s.skippedCount} not on controller", fontSize = 12.sp)
            LinearProgressIndicator(
                progress = { if (s.steps.isEmpty()) 0f else (s.doneCount + s.skippedCount).toFloat() / s.steps.size },
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            )
            val list = rememberLazyListState()
            LaunchedEffect(s.index) { list.animateScrollToItem((s.index - 3).coerceAtLeast(0)) }
            LazyColumn(Modifier.fillMaxSize(), state = list) {
                itemsIndexed(s.steps, key = { _, d -> d.id }) { i, d ->
                    val mark = when {
                        s.isDone(d.id) -> "✓"
                        s.isSkipped(d.id) -> "–"
                        else -> "·"
                    }
                    val color = when {
                        i == s.index -> MaterialTheme.colorScheme.primary
                        s.isDone(d.id) -> Green
                        s.isSkipped(d.id) -> Color.Gray
                        else -> Color.Unspecified
                    }
                    if (i == 0 || s.steps[i - 1].section != d.section) {
                        Text(
                            com.auxygen.dj.midi.ControlCatalog.deckName(d.id),
                            fontWeight = FontWeight.Bold, fontSize = 12.sp, color = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.padding(top = 8.dp, bottom = 2.dp),
                        )
                    }
                    Text(
                        "$mark  ${d.name}",
                        color = color, fontSize = 13.sp,
                        fontWeight = if (i == s.index) FontWeight.Bold else FontWeight.Normal,
                        modifier = Modifier.fillMaxWidth()
                            .background(if (i == s.index) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f) else Color.Transparent)
                            .clickable { vm.goTo(i) }
                            .padding(vertical = 3.dp, horizontal = 4.dp),
                    )
                }
            }
        }
        Spacer(Modifier.width(14.dp))

        // ---------------- right: current step
        Column(Modifier.weight(1.4f).fillMaxHeight().verticalScroll(rememberScrollState())) {
            if (!s.controllerOpen) {
                Text("Controller not connected. Plug in the Inpulse.", color = Color(0xFFE53935), fontWeight = FontWeight.Bold)
            }
            if (s.phase == MidiLearnViewModel.Phase.FINISHED) {
                Text("All done!", style = MaterialTheme.typography.headlineSmall, color = Green)
                Text("${s.doneCount} controls learned, ${s.skippedCount} skipped. Export the mapping below and send it to Claude, then try the Mapping test tab.")
            } else s.current?.let { def ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(def.name, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.width(8.dp))
                    Tag(when (def.gesture) { Gesture.PRESS -> "press"; Gesture.TOUCH -> "touch"; Gesture.MOVE -> "full sweep"; Gesture.TURN -> "turn both ways"; Gesture.LED -> "light only" })
                    if (def.shiftOf != null) { Spacer(Modifier.width(4.dp)); Tag("hold SHIFT", Amber) }
                    if (def.hardware) { Spacer(Modifier.width(4.dp)); Tag("hardware", Color.Gray) }
                }
                Text(def.prompt, fontSize = 16.sp, modifier = Modifier.padding(vertical = 6.dp))

                when (s.phase) {
                    MidiLearnViewModel.Phase.LED_SWEEP -> {
                        val c = s.ledCandidate
                        Text(
                            if (c != null) "Trying note ch${c.first} #0x%02X   (%d / %d)".format(c.second, s.sweepPos + 1, s.sweepTotal)
                            else "Tried every address. Nothing? Tap Not on my controller, or Start again.",
                            fontFamily = FontFamily.Monospace, fontSize = 14.sp, color = Amber,
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                            Button(onClick = vm::ledThatOne, enabled = c != null, colors = ButtonDefaults.buttonColors(containerColor = Green)) { Text("That one!") }
                            OutlinedButton(onClick = vm::ledRestart) { Text("Start again") }
                            OutlinedButton(onClick = vm::skip) { Text("Not on my controller") }
                            TextButton(onClick = vm::back, enabled = s.index > 0) { Text("Back") }
                        }
                    }
                    MidiLearnViewModel.Phase.LED_PICK -> {
                        val c = s.ledCandidate
                        Text("Is \"${def.name}\" lit now?", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Amber)
                        Text("Use ◀ / ▶ until exactly that light is on.", fontSize = 13.sp)
                        if (c != null) Text("note ch${c.first} #0x%02X".format(c.second), fontFamily = FontFamily.Monospace, fontSize = 14.sp)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                            OutlinedButton(onClick = { vm.ledStep(-1) }) { Text("◀ Previous") }
                            OutlinedButton(onClick = { vm.ledStep(1) }) { Text("Next ▶") }
                            Button(onClick = vm::ledSave, colors = ButtonDefaults.buttonColors(containerColor = Green)) { Text("Yes, save this light") }
                            OutlinedButton(onClick = vm::ledResume) { Text("Keep sweeping") }
                        }
                    }
                    MidiLearnViewModel.Phase.LED_CHECK -> {
                        Text("Did that button light up?", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Amber)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { vm.ledAnswer(true) }, colors = ButtonDefaults.buttonColors(containerColor = Green)) { Text("Yes, it lit up") }
                            OutlinedButton(onClick = { vm.ledAnswer(false) }) { Text("No light") }
                            TextButton(onClick = vm::redo) { Text("Redo") }
                        }
                    }
                    else -> {
                        val d = s.detected
                        Text(
                            d?.summary ?: "Waiting for the controller…",
                            fontFamily = FontFamily.Monospace, fontSize = 14.sp,
                            color = when { d == null -> Color.Gray; d.complete -> Green; else -> Amber },
                        )
                        if (d != null && !d.complete) {
                            Text(if (def.gesture == Gesture.TURN) "Keep turning, both directions…" else "Keep going, all the way to both ends…", fontSize = 12.sp, color = Amber)
                        }
                        s.conflictWith?.let {
                            Text("⚠ Same message as \"$it\". If the controller really sends the same thing here (e.g. no separate SHIFT function, or pads that don't change per mode), tap Save anyway; the app will tell them apart. Otherwise Redo.", color = Amber, fontSize = 13.sp)
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                            Button(onClick = { vm.save() }, enabled = d != null) { Text(if (s.conflictWith != null) "Save anyway" else "Save") }
                            OutlinedButton(onClick = vm::redo) { Text("Redo") }
                            OutlinedButton(onClick = vm::skip) { Text("Not on my controller") }
                            TextButton(onClick = vm::back, enabled = s.index > 0) { Text("Back") }
                        }
                        if (s.captured.isNotEmpty()) {
                            Column(Modifier.fillMaxWidth().padding(top = 8.dp).background(Color(0xFF111111)).padding(6.dp)) {
                                s.captured.forEach { Text(it, fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = Color(0xFFB2FF59)) }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.padding(top = 12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(checked = s.ledCheck, onCheckedChange = vm::setLedCheck)
                Text("  Check each button's LED while learning", fontSize = 13.sp)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("inpulse200mk2.json", vm.exportJson()))
                    Toast.makeText(ctx, "Mapping JSON copied", Toast.LENGTH_SHORT).show()
                }) { Text("Copy mapping JSON") }
                OutlinedButton(onClick = {
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "application/json"
                        putExtra(Intent.EXTRA_SUBJECT, "inpulse200mk2.json")
                        putExtra(Intent.EXTRA_TEXT, vm.exportJson())
                    }
                    ctx.startActivity(Intent.createChooser(send, "Share mapping"))
                }) { Text("Share…") }
                TextButton(onClick = { confirmReset = true }) { Text("Start over", color = Color(0xFFE57373)) }
            }
        }
    }

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text("Start over?") },
            text = { Text("This deletes everything learned so far.") },
            confirmButton = { TextButton(onClick = { vm.resetAll(); confirmReset = false }) { Text("Delete and restart") } },
            dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("Cancel") } },
        )
    }
}

@Composable
internal fun Tag(text: String, color: Color = MaterialTheme.colorScheme.secondary) =
    Text(
        text, fontSize = 11.sp, color = Color.Black,
        modifier = Modifier.background(color, shape = androidx.compose.foundation.shape.RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
    )
