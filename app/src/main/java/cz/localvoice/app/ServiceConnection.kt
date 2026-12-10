package cz.localvoice.app

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal object ServiceConnection {
    private val state = MutableStateFlow(false)
    private val placement = MutableStateFlow(false)
    private val preparing = MutableStateFlow<ModelSpec?>(null)
    val connected = state.asStateFlow()
    val placementOpen = placement.asStateFlow()
    // The cleanup model the app is loading for its first use, if any.
    val preparingCleanup = preparing.asStateFlow()

    fun update(connected: Boolean) { state.value = connected }
    fun updatePlacement(open: Boolean) { placement.value = open }
    fun updatePreparingCleanup(model: ModelSpec?) { preparing.value = model }
}
