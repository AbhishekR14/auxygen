package com.auxygen.dj.spotify

import com.auxygen.dj.midi.ControllerMapping
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.math.roundToInt

/** Where the client id and tokens are kept (SharedPreferences on the phone). */
interface SpotifyStore {
    var clientId: String
    var tokens: Tokens?
}

/** Stops the decks while Spotify is in charge, so Spotify audio never overlaps the decks. */
interface DeckLock {
    fun lockDecks()
    fun unlockDecks()
}

data class SpotifyState(
    val clientId: String = "",
    val redirectUri: String = LoopbackReceiver.REGISTERED_URI,
    val connected: Boolean = false,
    val signingIn: Boolean = false,
    val user: SpotifyUser? = null,
    val playback: Playback? = null,
    /** Estimated position, moved forward between polls while playing. */
    val progressMs: Long = 0,
    val devices: List<SpotifyDevice> = emptyList(),
    val playlists: List<SpotifyPlaylist> = emptyList(),
    val browseIndex: Int = 0,
    val remoteMode: Boolean = false,
    val volumePercent: Int? = null,
    val error: String? = null,
    val info: String? = null,
)

/**
 * Spotify remote mode: the Inpulse controls the Spotify app on the phone (or any Spotify Connect
 * device) through the Web API. Spotify plays the audio itself; Auxygen never touches it, and the
 * decks are locked while remote mode is on (Spotify's developer policy forbids mixing its audio
 * with anything else).
 */
class SpotifyRemote(
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    http: HttpTransport,
    private val store: SpotifyStore,
    private val decks: DeckLock,
    private val openUrl: (String) -> Unit,
    /** This phone's name in Spotify Connect (Build.MODEL), preferred when nothing is playing yet. */
    private val thisDeviceName: String = "",
    accountsBase: String = SpotifyAuth.ACCOUNTS,
    apiBase: String = SpotifyApi.API,
    private val newReceiver: () -> LoopbackReceiver = { LoopbackReceiver() },
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val auth = SpotifyAuth(http, accountsBase, now)
    private val tokenSource = object : AccessTokens {
        override fun current(): String {
            val t = store.tokens ?: throw SpotifyException(401, "Not signed in", NOT_SIGNED_IN)
            return if (t.expired(now())) refreshNow() else t.accessToken
        }

        override fun refreshNow(): String {
            val rt = store.tokens?.refreshToken ?: throw SpotifyException(401, "Not signed in", NOT_SIGNED_IN)
            val t = try {
                auth.refresh(store.clientId, rt)
            } catch (e: SpotifyException) {
                throw SpotifyException(401, "Spotify signed you out", NOT_SIGNED_IN)
            }
            store.tokens = t
            return t.accessToken
        }
    }
    private val api = SpotifyApi(http, tokenSource, apiBase)
    private val mutex = Mutex()

    private val _state = MutableStateFlow(SpotifyState(clientId = store.clientId, connected = store.tokens != null))
    val state: StateFlow<SpotifyState> = _state
    private val _leds = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    /** LEDs to show in remote mode (empty when off). */
    val leds: StateFlow<Map<String, Boolean>> = _leds

    private var visible = false
    private var polledAt = 0L
    private var backoffUntil = 0L
    private var started = false
    private var loginJob: Job? = null
    private var receiver: LoopbackReceiver? = null
    private var seekJob: Job? = null
    private var volumeJob: Job? = null
    private var pendingVolume: Int? = null
    private var pollSoonJob: Job? = null

    /** Starts polling. Call once. */
    fun start() {
        if (started) return
        started = true
        if (_state.value.connected) scope.launch { refreshAll() }
        scope.launch {
            var tick = 0
            while (isActive) {
                if (shouldPoll() && tick % (POLL_MS / TICK_MS).toInt() == 0 && seekJob?.isActive != true) pollPlayer()
                tickProgress()
                tick++
                delay(TICK_MS)
            }
        }
    }

    private fun shouldPoll() = _state.value.connected && (visible || _state.value.remoteMode) && now() >= backoffUntil

    /** The Spotify screen is showing (poll while it is, or while remote mode is on). */
    fun setVisible(v: Boolean) {
        visible = v
        if (v && _state.value.connected) pollSoon(0)
    }

    // ------------------------------------------------------------------ sign-in

    fun setClientId(id: String) {
        store.clientId = id.trim()
        _state.update { it.copy(clientId = id.trim()) }
    }

    fun login() {
        val clientId = store.clientId.trim()
        if (clientId.isEmpty()) return setError("Enter your Spotify app's Client ID first.")
        cancelLogin()
        loginJob = scope.launch {
            _state.update { it.copy(signingIn = true, error = null, info = "Finish signing in to Spotify in the browser…") }
            val r = try { withContext(io) { newReceiver() } } catch (e: IOException) {
                _state.update { it.copy(signingIn = false, info = null) }
                return@launch setError("Couldn't start the sign-in listener: ${e.message}")
            }
            receiver = r
            try {
                val verifier = Pkce.verifier()
                val st = Pkce.state()
                openUrl(auth.authorizeUrl(clientId, r.redirectUri, Pkce.challenge(verifier), st))
                val res = withContext(io) { r.await() }
                when {
                    res == null -> setError("Sign-in timed out or was cancelled.")
                    res.error != null -> setError("Spotify sign-in was cancelled (${res.error}).")
                    res.state != st || res.code == null -> setError("The sign-in answer didn't match. Try again.")
                    else -> {
                        val t = withContext(io) { auth.exchange(clientId, res.code, r.redirectUri, verifier) }
                        store.tokens = t
                        _state.update { it.copy(connected = true, error = null, info = null) }
                        refreshAll()
                    }
                }
            } catch (e: SpotifyException) {
                setError(e.message)
            } catch (e: IOException) {
                setError("No connection to Spotify (${e.message}).")
            } finally {
                withContext(NonCancellable) { r.close() }
                receiver = null
                _state.update { it.copy(signingIn = false, info = if (it.error == null) it.info else null) }
            }
        }
    }

    fun cancelLogin() {
        receiver?.close()  // unblocks await()
        loginJob?.cancel()
    }

    fun logout() {
        setRemoteMode(false)
        cancelLogin()
        store.tokens = null
        _state.value = SpotifyState(clientId = store.clientId)
    }

    // ------------------------------------------------------------------ remote mode

    fun setRemoteMode(on: Boolean) {
        val s = _state.value
        if (on == s.remoteMode) return
        if (on && !s.connected) return setError("Connect Spotify first.")
        if (on) decks.lockDecks() else decks.unlockDecks()
        _state.update { it.copy(remoteMode = on, error = null) }
        updateLeds()
        if (on) pollSoon(0)
    }

    /**
     * A controller event as MidiHub delivers it: the index of the control in [mapping] (resolved by
     * the native MIDI thread) and its value. Ignored unless remote mode is on.
     */
    fun onResolved(mapping: ControllerMapping, control: Int, value: Int) {
        if (!_state.value.remoteMode) return
        val c = mapping.controls.getOrNull(control) ?: return
        onControl(c.id, value, c.maxValue)
    }

    fun onControl(id: String, value: Int, maxValue: Int) {
        if (!_state.value.remoteMode) return
        RemoteControls.commandFor(id, value, maxValue)?.let(::perform)
    }

    fun perform(c: RemoteCommand) {
        if (!_state.value.connected) return
        when (c) {
            RemoteCommand.TogglePlay -> togglePlay()
            RemoteCommand.PreviousOrRestart -> if (_state.value.progressMs > RESTART_THRESHOLD_MS) restart() else command { previous() }
            RemoteCommand.Restart -> restart()
            RemoteCommand.Next -> command { next() }
            is RemoteCommand.Seek -> seekBy(c.deltaMs)
            is RemoteCommand.Browse -> select(_state.value.browseIndex + c.delta)
            RemoteCommand.PlaySelected -> playPlaylist(_state.value.browseIndex)
            RemoteCommand.ToggleShuffle -> {
                val on = !(_state.value.playback?.shuffle ?: false)
                patchPlayback { it.copy(shuffle = on) }
                command { shuffle(on) }
            }
            RemoteCommand.CycleRepeat -> {
                val next = when (_state.value.playback?.repeat ?: "off") { "off" -> "context"; "context" -> "track"; else -> "off" }
                patchPlayback { it.copy(repeat = next) }
                command { repeat(next) }
            }
            is RemoteCommand.Volume -> setVolume((c.fraction * 100).roundToInt())
        }
    }

    // ------------------------------------------------------------------ screen actions

    fun select(index: Int) {
        val n = _state.value.playlists.size
        _state.update { it.copy(browseIndex = if (n == 0) 0 else index.coerceIn(0, n - 1)) }
    }

    fun playPlaylist(index: Int) {
        val p = _state.value.playlists.getOrNull(index) ?: return setError("No playlist to play. Refresh the list.")
        select(index)
        _state.update { it.copy(info = "Playing \"${p.name}\"") }
        command { play(targetDevice(), p.uri) }
    }

    fun transferTo(deviceId: String) = command { transfer(deviceId, play = true) }

    fun setVolume(percent: Int) {
        val v = percent.coerceIn(0, 100)
        pendingVolume = v
        _state.update { it.copy(volumePercent = v) }
        if (volumeJob?.isActive == true) return
        volumeJob = scope.launch {
            // Faders send dozens of messages a second: send the latest value at most every 200 ms.
            while (true) {
                delay(VOLUME_SETTLE_MS)
                val p = pendingVolume ?: break
                pendingVolume = null
                call { volume(p) }
                if (pendingVolume == null) break
            }
        }
    }

    fun togglePlay() {
        val playing = _state.value.playback?.isPlaying == true
        patchPlayback { it.copy(isPlaying = !playing) }
        command { if (playing) pause() else play(targetDevice()) }
    }

    fun refresh() = scope.launch { refreshAll() }

    fun clearMessage() = _state.update { it.copy(error = null, info = null) }

    // ------------------------------------------------------------------ internals

    private fun restart() {
        _state.update { it.copy(progressMs = 0) }
        polledAt = now()
        command { seek(0) }
    }

    private fun seekBy(deltaMs: Long) {
        val s = _state.value
        val dur = s.playback?.item?.durationMs ?: return
        val target = (s.progressMs + deltaMs).coerceIn(0, (dur - 1000).coerceAtLeast(0))
        _state.update { it.copy(progressMs = target) }
        polledAt = now()
        if (seekJob?.isActive == true) return
        // A jog turn sends many small messages: wait for the hand to settle, then seek once.
        seekJob = scope.launch {
            delay(SEEK_SETTLE_MS)
            call { seek(_state.value.progressMs) }
            pollSoon()
        }
    }

    /** The device to name when nothing is active: this phone if Spotify knows it, else any phone. */
    private fun targetDevice(): String? {
        val s = _state.value
        if (s.playback?.device?.isActive == true || s.devices.any { it.isActive }) return null
        val d = s.devices
        return (d.firstOrNull { it.name.equals(thisDeviceName, ignoreCase = true) }
            ?: d.firstOrNull { it.type.equals("Smartphone", ignoreCase = true) }
            ?: d.firstOrNull())?.id
    }

    private fun command(block: SpotifyApi.() -> Unit) {
        scope.launch {
            // A command that went through clears the last error; a background poll doesn't.
            if (call(block) != null) _state.update { it.copy(error = null) }
            pollSoon()
        }
    }

    private suspend fun refreshAll() {
        val me = call { me() } ?: return
        _state.update { it.copy(user = me) }
        call { devices() }?.let { d -> _state.update { it.copy(devices = d) } }
        call { playlists() }?.let { p ->
            _state.update { it.copy(playlists = p, browseIndex = it.browseIndex.coerceIn(0, (p.size - 1).coerceAtLeast(0))) }
        }
        pollPlayer()
    }

    private suspend fun pollPlayer() {
        val p = call { player() ?: NO_PLAYBACK }
        if (p == null) return
        val playback = p.takeUnless { it === NO_PLAYBACK }
        if (seekJob?.isActive == true) return  // a seek is on its way: don't jump back
        polledAt = now()
        _state.update {
            it.copy(
                playback = playback,
                progressMs = playback?.progressMs ?: 0,
                volumePercent = if (volumeJob?.isActive == true) it.volumePercent else playback?.device?.volumePercent ?: it.volumePercent,
            )
        }
        if (playback == null && (visible || _state.value.remoteMode)) {
            call { devices() }?.let { d -> _state.update { it.copy(devices = d) } }
        }
        updateLeds()
    }

    private fun pollSoon(delayMs: Long = POLL_SOON_MS) {
        pollSoonJob?.cancel()
        pollSoonJob = scope.launch { delay(delayMs); pollPlayer() }
    }

    private fun tickProgress() {
        val s = _state.value
        val p = s.playback ?: return
        if (!p.isPlaying) return
        val dur = p.item?.durationMs ?: return
        val t = now()
        val est = (s.progressMs + (t - polledAt)).coerceAtMost(dur)
        polledAt = t
        _state.update { it.copy(progressMs = est) }
    }

    private fun patchPlayback(f: (Playback) -> Playback) {
        _state.update { s -> s.playback?.let { s.copy(playback = f(it)) } ?: s }
        updateLeds()
    }

    private fun updateLeds() {
        val s = _state.value
        _leds.value = if (!s.remoteMode) emptyMap()
        else RemoteControls.leds(s.playback?.isPlaying == true, s.playback?.shuffle == true, s.playback?.repeat ?: "off")
    }

    /** Runs one API call off the main thread, one at a time. Errors land in [SpotifyState.error]. */
    private suspend fun <T> call(block: SpotifyApi.() -> T): T? = try {
        mutex.withLock { withContext(io) { api.block() } }
    } catch (e: SpotifyException) {
        onError(e)
        null
    } catch (e: IOException) {
        setError("No connection to Spotify (${e.message ?: e.javaClass.simpleName}).")
        null
    } catch (e: org.json.JSONException) {
        setError("Spotify sent something unexpected (${e.message}).")
        null
    }

    private fun onError(e: SpotifyException) {
        when {
            e.reason == NOT_SIGNED_IN -> {
                setRemoteMode(false)
                store.tokens = null
                _state.update { SpotifyState(clientId = store.clientId, error = "Spotify signed you out. Connect again.") }
            }
            e.reason == "PREMIUM_REQUIRED" || (e.status == 403 && e.message.contains("premium", ignoreCase = true)) ->
                setError("Spotify Premium is needed to control playback.")
            e.reason == "NO_ACTIVE_DEVICE" || e.status == 404 ->
                setError("No active Spotify device. Open Spotify on this phone, or pick a device.")
            e.status == 429 -> {
                val s = e.retryAfterSec ?: 5
                backoffUntil = now() + s * 1000L
                setError("Spotify asked us to slow down. Trying again in $s s.")
            }
            else -> setError("Spotify: ${e.message}")
        }
    }

    private fun setError(msg: String) = _state.update { it.copy(error = msg) }

    companion object {
        const val TICK_MS = 250L
        const val POLL_MS = 1000L
        const val POLL_SOON_MS = 400L
        const val SEEK_SETTLE_MS = 250L
        const val VOLUME_SETTLE_MS = 200L
        const val RESTART_THRESHOLD_MS = 3000L
        const val NOT_SIGNED_IN = "AUXYGEN_NOT_SIGNED_IN"
        private val NO_PLAYBACK = Playback(false, 0, null, null, false, "off", null)
    }
}
