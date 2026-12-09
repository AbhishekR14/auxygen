package com.auxygen.dj.ui

import android.Manifest
import android.app.Application
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.auxygen.dj.app
import com.auxygen.dj.library.SourceEntity
import com.auxygen.dj.library.TrackEntity
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryViewModel(app: Application) : AndroidViewModel(app) {
    val repo = app.app.library
    val query = MutableStateFlow("")
    val sort = MutableStateFlow("title")
    val selected = MutableStateFlow<String?>(null)

    val tracks: StateFlow<List<TrackEntity>> = combine(query, sort) { q, s -> q to s }
        .flatMapLatest { (q, s) -> repo.tracks(q, s) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val sources: StateFlow<List<SourceEntity>> = repo.sources.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val total: StateFlow<Int> = repo.trackCount.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    fun addFolder(uri: Uri) = repo.addFolder(uri)
    fun addPhoneMusic() = repo.addMediaStore()
    fun remove(s: SourceEntity) = repo.removeSource(s)
    fun rescan() = repo.rescan()
}

@Composable
fun LibraryScreen(vm: LibraryViewModel) {
    val tracks by vm.tracks.collectAsStateWithLifecycle()
    val sources by vm.sources.collectAsStateWithLifecycle()
    val total by vm.total.collectAsStateWithLifecycle()
    val scan by vm.repo.scan.collectAsStateWithLifecycle()
    val query by vm.query.collectAsStateWithLifecycle()
    val sort by vm.sort.collectAsStateWithLifecycle()
    val selected by vm.selected.collectAsStateWithLifecycle()

    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> uri?.let(vm::addFolder) }
    val askAudio = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) vm.addPhoneMusic() }
    val hasPhoneMusic = sources.any { it.kind == SourceEntity.KIND_MEDIASTORE }

    Row(Modifier.fillMaxSize()) {
        // ---------------- sources
        Column(Modifier.weight(0.8f).fillMaxHeight().verticalScroll(rememberScrollState())) {
            Text("Where your songs come from", fontWeight = FontWeight.Bold)
            Text("Local files only (MP3, AAC/M4A, FLAC, WAV…).", fontSize = 12.sp, color = Color.Gray)
            Spacer(Modifier.padding(top = 6.dp))
            Button(onClick = { pickFolder.launch(null) }, modifier = Modifier.fillMaxWidth()) { Text("+ Pick a folder") }
            Text("e.g. Download or Music/DJ. Subfolders are included.", fontSize = 11.sp, color = Color.Gray)
            Spacer(Modifier.padding(top = 4.dp))
            OutlinedButton(
                onClick = {
                    if (vm.repo.hasAudioPermission()) vm.addPhoneMusic() else askAudio.launch(Manifest.permission.READ_MEDIA_AUDIO)
                },
                enabled = !hasPhoneMusic,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(if (hasPhoneMusic) "All phone music added" else "+ Use all music on this phone") }
            Text("Finds every song Android knows about. Asks for the Music & audio permission.", fontSize = 11.sp, color = Color.Gray)

            Spacer(Modifier.padding(top = 10.dp))
            sources.forEach { src ->
                Column(
                    Modifier.fillMaxWidth().padding(vertical = 3.dp)
                        .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(8.dp)).padding(8.dp)
                ) {
                    Text(if (src.kind == SourceEntity.KIND_FOLDER) "📁 ${src.label}" else "📱 ${src.label}", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${src.trackCount} tracks", fontSize = 12.sp)
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = { vm.remove(src) }) { Text("Remove", fontSize = 12.sp) }
                    }
                }
            }
            if (sources.isNotEmpty()) {
                OutlinedButton(onClick = vm::rescan, enabled = !scan.running, modifier = Modifier.fillMaxWidth()) { Text("Rescan") }
            }
            if (scan.running) {
                Text("Scanning ${scan.label}… ${scan.done}${if (scan.total > 0) " / ${scan.total}" else ""}", fontSize = 12.sp)
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
        Spacer(Modifier.width(14.dp))

        // ---------------- tracks
        Column(Modifier.weight(1.6f).fillMaxHeight()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = query, onValueChange = { vm.query.value = it },
                    placeholder = { Text("Search title, artist, album") }, singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Text("${tracks.size} / $total", fontSize = 12.sp)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("title" to "Title", "artist" to "Artist", "recent" to "Recently added", "folder" to "Folder").forEach { (k, label) ->
                    FilterChip(selected = sort == k, onClick = { vm.sort.value = k }, label = { Text(label, fontSize = 12.sp) })
                }
            }
            if (total == 0 && !scan.running) {
                Text("No songs yet. Pick a folder or add all phone music on the left.", modifier = Modifier.padding(16.dp), color = Color.Gray)
            }
            LazyColumn(Modifier.fillMaxSize()) {
                items(tracks, key = { it.uri }) { t ->
                    val sel = t.uri == selected
                    Row(
                        Modifier.fillMaxWidth()
                            .background(if (sel) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                            .clickable { vm.selected.value = t.uri }
                            .padding(vertical = 5.dp, horizontal = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(t.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium, fontSize = 14.sp)
                            Text(
                                listOf(t.artist, t.album, t.folder).filter { it.isNotBlank() }.joinToString(" · "),
                                maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 11.sp, color = Color.Gray,
                            )
                        }
                        Text(formatDuration(t.durationMs), fontSize = 12.sp, color = Color.Gray)
                    }
                }
            }
        }
    }
}

internal fun formatDuration(ms: Long): String {
    if (ms <= 0) return "--:--"
    val s = ms / 1000
    return "%d:%02d".format(s / 60, s % 60)
}
