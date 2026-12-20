package com.auxygen.dj.midi

import android.content.Context
import com.auxygen.dj.DiagLog
import com.auxygen.dj.engine.EngineActions
import com.auxygen.dj.engine.EngineBridge
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File

/**
 * Loads/saves inpulse200mk2.json. The copy you learn on the phone (files dir) wins over the
 * one bundled in assets. Every change is pushed to the native resolver immediately.
 */
class MappingStore(private val context: Context) {
    private val file = File(context.filesDir, "mappings/$FILE_NAME")
    private val _mapping = MutableStateFlow(ControllerMapping())
    val mapping: StateFlow<ControllerMapping> = _mapping

    /** Where the current mapping came from: "learned", "bundled" (the starter map) or "none". */
    var source: String = "none"
        private set

    fun load() {
        val text = when {
            file.exists() -> { source = "learned"; file.readText() }
            else -> runCatching { context.assets.open("mappings/$FILE_NAME").bufferedReader().readText() }
                .getOrNull()?.also { source = "bundled" }
        }
        var m = text?.let { runCatching { ControllerMapping.fromJson(it) }.onFailure { e -> DiagLog.log("Mapping JSON invalid: ${e.message}") }.getOrNull() }
        if (m != null && m.schema < ControllerMapping.SCHEMA) {
            // Phase 1 guessed the layout (8 pads, 3-band EQ...). Keep a backup, start fresh.
            if (source == "learned") file.renameTo(File(file.parentFile, "$FILE_NAME.schema${m.schema}.bak"))
            DiagLog.log("Mapping: discarded old schema ${m.schema} mapping (layout changed in Phase 1b)")
            m = null
            source = "none"
        }
        set(m ?: ControllerMapping(), persist = false)
        DiagLog.log("Mapping loaded ($source): ${_mapping.value.controls.size} controls")
    }

    /**
     * false while Spotify remote mode has the controller: the native engine then ignores every
     * control (the MIDI still reaches Kotlin through MidiHub). Survives mapping changes.
     */
    var engineActionsEnabled: Boolean = true
        set(v) {
            field = v
            EngineBridge.setActionTable(if (v) EngineActions.table(_mapping.value) else IntArray(0))
        }

    fun set(m: ControllerMapping, persist: Boolean = true) {
        _mapping.value = m
        EngineBridge.mappingLoad(m.toFlat())
        EngineBridge.setActionTable(if (engineActionsEnabled) EngineActions.table(m) else IntArray(0))
        if (persist) {
            file.parentFile?.mkdirs()
            file.writeText(m.toJson())
            source = "learned"
        }
    }

    fun reset() {
        file.delete()
        load()
    }

    companion object {
        const val FILE_NAME = "inpulse200mk2.json"
    }
}
