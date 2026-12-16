package cz.localvoice.app

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal object ServiceConnection {
    private val state = MutableStateFlow(false)
    private val placement = MutableStateFlow(false)
    private val dashboard = MutableStateFlow(false)
    val appVisible = dashboard.asStateFlow()
    val connected = state.asStateFlow()
    val placementOpen = placement.asStateFlow()

    fun update(connected: Boolean) { state.value = connected }
    fun updatePlacement(open: Boolean) { placement.value = open }
    fun updateAppVisible(visible: Boolean) { dashboard.value = visible }
}
