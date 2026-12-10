package cz.localvoice.app

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal object ServiceConnection {
    private val state = MutableStateFlow(false)
    private val placement = MutableStateFlow(false)
    private val preparing = MutableStateFlow<ModelSpec?>(null)
    private val dictation = MutableStateFlow(false)
    val connected = state.asStateFlow()
    val placementOpen = placement.asStateFlow()
    // The cleanup model the app is loading for its first use, if any.
    val preparingCleanup = preparing.asStateFlow()
    // True while the floating microphone owns a dictation session. Both sides update and check these on the
    // main thread, so a warm-up and a dictation cannot both pass their check.
    val dictating = dictation.asStateFlow()

    fun update(connected: Boolean) { state.value = connected }
    fun updatePlacement(open: Boolean) { placement.value = open }
    fun updatePreparingCleanup(model: ModelSpec?) { preparing.value = model }
    fun updateDictating(active: Boolean) { dictation.value = active }
}
