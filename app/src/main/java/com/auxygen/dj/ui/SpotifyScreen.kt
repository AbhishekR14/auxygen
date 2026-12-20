package com.auxygen.dj.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.auxygen.dj.app
import com.auxygen.dj.spotify.RemoteCommand
import com.auxygen.dj.spotify.RemoteControls
import com.auxygen.dj.spotify.SpotifyState

interface SpotifyActions {
    fun setVisible(v: Boolean)
    fun setClientId(id: String)
    fun login()
    fun cancelLogin()
    fun logout()
    fun setRemoteMode(on: Boolean)
    fun perform(c: RemoteCommand)
    fun setVolume(percent: Int)
    fun select(index: Int)
    fun playPlaylist(index: Int)
    fun transferTo(deviceId: String)
    fun refresh()
    fun clearMessage()
    fun openSpotifyApp()
}

class SpotifyViewModel(private val application: Application) : AndroidViewModel(application), SpotifyActions {
    private val remote = application.app.spotify
    val ui = remote.state

    override fun setVisible(v: Boolean) = remote.setVisible(v)
    override fun setClientId(id: String) = remote.setClientId(id)
    override fun login() = remote.login()
    override fun cancelLogin() = remote.cancelLogin()
    override fun logout() = remote.logout()
    override fun setRemoteMode(on: Boolean) = remote.setRemoteMode(on)
    override fun perform(c: RemoteCommand) = remote.perform(c)
    override fun setVolume(percent: Int) = remote.setVolume(percent)
    override fun select(index: Int) = remote.select(index)
    override fun playPlaylist(index: Int) = remote.playPlaylist(index)
    override fun transferTo(deviceId: String) = remote.transferTo(deviceId)
    override fun refresh() { remote.refresh() }
    override fun clearMessage() = remote.clearMessage()

    override fun openSpotifyApp() {
        val pm = application.packageManager
        val intent = pm.getLaunchIntentForPackage(SPOTIFY_PACKAGE)
            ?: Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$SPOTIFY_PACKAGE"))
        application.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    companion object { const val SPOTIFY_PACKAGE = "com.spotify.music" }
}

private val SpotifyGreen = Color(0xFF1DB954)

@Composable
fun SpotifyScreen(vm: SpotifyViewModel) {
    val s by vm.ui.collectAsStateWithLifecycle()
    SpotifyContent(s, vm)
}

@Composable
fun SpotifyContent(s: SpotifyState, a: SpotifyActions) {
    DisposableEffect(Unit) {
        a.setVisible(true)
        onDispose { a.setVisible(false) }
    }
    Column(Modifier.fillMaxSize()) {
        s.error?.let { Banner(it, Color(0xFFB71C1C), a::clearMessage) }
        if (s.error == null) s.info?.let { Banner(it, Color(0xFF37474F), a::clearMessage) }
        if (!s.connected) SetupPane(s, a) else ConnectedPane(s, a)
    }
}

@Composable
private fun Banner(text: String, color: Color, onClose: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(bottom = 6.dp).background(color, RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, Modifier.weight(1f), fontSize = 13.sp, color = Color.White)
        Text("✕", Modifier.clickable(onClick = onClose).padding(4.dp), color = Color.White)
    }
}

// ---------------------------------------------------------------- not connected

@Composable
private fun SetupPane(s: SpotifyState, a: SpotifyActions) {
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(Modifier.weight(1.3f).fillMaxHeight().verticalScroll(rememberScrollState())) {
            Text("Spotify remote mode", fontWeight = FontWeight.Bold, fontSize = 18.sp)
            Text(
                "The Inpulse controls the Spotify app: play, skip, seek, playlists, volume. Spotify plays the music " +
                    "itself, so there's no mixing and the decks are off while remote mode is on. Needs Spotify Premium.",
                fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            Text("One-time setup", fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Step(1, "On a computer, open developer.spotify.com/dashboard and create an app (Web API).")
            Step(2, "Add this Redirect URI to the app exactly:")
            Text(
                s.redirectUri, fontFamily = FontFamily.Monospace, fontSize = 13.sp,
                modifier = Modifier.padding(start = 22.dp, top = 2.dp, bottom = 2.dp)
                    .background(Color(0xFF263238), RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
            )
            Step(3, "Under User Management, add your Spotify account's email.")
            Step(4, "Paste the app's Client ID into the Client ID box and tap Connect Spotify.")
        }
        Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            var id by remember(s.clientId) { mutableStateOf(s.clientId) }
            OutlinedTextField(
                value = id,
                onValueChange = { id = it.trim(); a.setClientId(it) },
                label = { Text("Client ID") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                modifier = Modifier.fillMaxWidth(),
            )
            if (s.signingIn) {
                Text("Waiting for Spotify in the browser…", fontSize = 13.sp)
                OutlinedButton(onClick = a::cancelLogin) { Text("Cancel") }
            } else {
                Button(
                    onClick = a::login, enabled = id.isNotBlank(),
                    colors = ButtonDefaults.buttonColors(containerColor = SpotifyGreen, contentColor = Color.Black),
                ) { Text("Connect Spotify", fontWeight = FontWeight.Bold) }
            }
            Text(
                "Sign-in happens in your browser. Auxygen never sees your password; it keeps a token on this phone.",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun Step(n: Int, text: String) {
    Row(Modifier.padding(vertical = 2.dp)) {
        Text("$n.", Modifier.width(22.dp), fontSize = 13.sp, fontWeight = FontWeight.Bold)
        Text(text, fontSize = 13.sp)
    }
}

// ---------------------------------------------------------------- connected

@Composable
private fun ConnectedPane(s: SpotifyState, a: SpotifyActions) {
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1.15f).fillMaxHeight().verticalScroll(rememberScrollState())) {
            NowPlayingCard(s, a)
            Spacer(Modifier.height(6.dp))
            DevicesRow(s, a)
        }
        Column(Modifier.weight(1f).fillMaxHeight()) { RemoteModeCard(s, a) }
        Column(Modifier.weight(1f).fillMaxHeight()) { PlaylistList(s, a) }
    }
}

@Composable
private fun NowPlayingCard(s: SpotifyState, a: SpotifyActions) {
    val p = s.playback
    val item = p?.item
    Column(Modifier.fillMaxWidth().background(Color(0xFF1E1E1E), RoundedCornerShape(10.dp)).padding(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                s.user?.let { "● ${it.name}" + (it.product?.let { pr -> " · ${pr.replaceFirstChar(Char::uppercase)}" } ?: "") } ?: "● Connected",
                fontSize = 12.sp, color = SpotifyGreen, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            TextButton(onClick = a::logout) { Text("Disconnect", fontSize = 12.sp) }
        }
        Text(item?.name ?: "Nothing playing", fontWeight = FontWeight.Bold, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            item?.let { listOf(it.artists, it.album).filter(String::isNotEmpty).joinToString(" · ") }
                ?: "Pick a playlist, or press PLAY on the controller",
            fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(6.dp))
        val dur = item?.durationMs ?: 0
        LinearProgressIndicator(
            progress = { if (dur > 0) (s.progressMs.toFloat() / dur).coerceIn(0f, 1f) else 0f },
            modifier = Modifier.fillMaxWidth().height(4.dp), color = SpotifyGreen,
        )
        Row(Modifier.fillMaxWidth()) {
            Text(time(s.progressMs), fontSize = 11.sp, fontFamily = FontFamily.Monospace)
            Spacer(Modifier.weight(1f))
            Text(time(dur), fontSize = 11.sp, fontFamily = FontFamily.Monospace)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            // Plain symbols, not emoji, so "on" can show in green.
            Transport("⇄", p?.shuffle == true) { a.perform(RemoteCommand.ToggleShuffle) }
            Transport("⏮") { a.perform(RemoteCommand.PreviousOrRestart) }
            Transport(if (p?.isPlaying == true) "❚❚" else "▶", true, big = true) { a.perform(RemoteCommand.TogglePlay) }
            Transport("⏭") { a.perform(RemoteCommand.Next) }
            Transport(if (p?.repeat == "track") "↻1" else "↻", p != null && p.repeat != "off") { a.perform(RemoteCommand.CycleRepeat) }
        }
        val vol = s.volumePercent
        if (vol != null && p?.device?.supportsVolume != false) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("🔊", fontSize = 13.sp)
                Slider(value = vol / 100f, onValueChange = { a.setVolume((it * 100).toInt()) }, modifier = Modifier.weight(1f).height(28.dp))
                Text("$vol", fontSize = 11.sp, modifier = Modifier.width(26.dp))
            }
        }
    }
}

@Composable
private fun Transport(label: String, lit: Boolean = false, big: Boolean = false, onClick: () -> Unit) {
    Text(
        label,
        fontSize = if (big) 22.sp else 18.sp,
        color = if (lit) SpotifyGreen else Color(0xFFBDBDBD),
        modifier = Modifier.clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 4.dp),
    )
}

@Composable
private fun DevicesRow(s: SpotifyState, a: SpotifyActions) {
    Text("Plays on", fontSize = 12.sp, fontWeight = FontWeight.Bold)
    if (s.devices.isEmpty()) {
        Text("No Spotify devices found. Open Spotify on this phone once, then refresh.", fontSize = 12.sp)
    }
    s.devices.forEach { d ->
        Row(
            Modifier.fillMaxWidth().clickable(enabled = d.id != null && !d.isActive) { d.id?.let(a::transferTo) }.padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(if (d.isActive) "●" else "○", color = if (d.isActive) SpotifyGreen else Color.Gray, fontSize = 12.sp)
            Spacer(Modifier.width(6.dp))
            Text("${d.name} · ${d.type}", fontSize = 12.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!d.isActive && d.id != null) Text("Play here", fontSize = 11.sp, color = SpotifyGreen)
        }
    }
    Row {
        TextButton(onClick = a::openSpotifyApp) { Text("Open Spotify", fontSize = 12.sp) }
        TextButton(onClick = a::refresh) { Text("Refresh", fontSize = 12.sp) }
    }
}

@Composable
private fun RemoteModeCard(s: SpotifyState, a: SpotifyActions) {
    val on = s.remoteMode
    Column(
        Modifier.fillMaxSize()
            .border(2.dp, if (on) SpotifyGreen else Color(0xFF424242), RoundedCornerShape(10.dp))
            .padding(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Controller → Spotify", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                Text(
                    if (on) "On: decks are off, Spotify plays through the controller" else "Off: the controller plays the decks",
                    fontSize = 11.sp, color = if (on) SpotifyGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = on, onCheckedChange = a::setRemoteMode,
                colors = SwitchDefaults.colors(checkedTrackColor = SpotifyGreen, checkedThumbColor = Color.Black),
            )
        }
        Spacer(Modifier.height(6.dp))
        Column(Modifier.verticalScroll(rememberScrollState())) {
            RemoteControls.LEGEND.forEach { (control, action) ->
                Row(Modifier.padding(vertical = 1.dp)) {
                    Text(control, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(118.dp))
                    Text(action, fontSize = 11.sp)
                }
            }
        }
    }
}

@Composable
private fun PlaylistList(s: SpotifyState, a: SpotifyActions) {
    Text("Playlists (${s.playlists.size})", fontWeight = FontWeight.Bold, fontSize = 13.sp)
    val list = rememberLazyListState()
    LaunchedEffect(s.browseIndex) { if (s.playlists.isNotEmpty()) list.animateScrollToItem((s.browseIndex - 2).coerceAtLeast(0)) }
    LazyColumn(state = list, modifier = Modifier.fillMaxSize()) {
        itemsIndexed(s.playlists, key = { _, p -> p.id }) { i, p ->
            val sel = i == s.browseIndex
            val playing = s.playback?.contextUri == p.uri
            Row(
                Modifier.fillMaxWidth()
                    .background(if (sel) Color(0xFF2E3B2F) else Color.Transparent, RoundedCornerShape(6.dp))
                    .clickable { a.playPlaylist(i) }
                    .padding(horizontal = 6.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(if (playing) "♪" else if (sel) "›" else " ", color = SpotifyGreen, modifier = Modifier.width(14.dp), fontSize = 13.sp)
                Column(Modifier.weight(1f)) {
                    Text(p.name, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = if (playing) SpotifyGreen else Color.White)
                    Text(listOfNotNull(p.owner.takeIf { it.isNotEmpty() }, p.trackCount?.let { "$it tracks" }).joinToString(" · "),
                        fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                }
            }
        }
    }
}

private fun time(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return "%d:%02d".format(s / 60, s % 60)
}
