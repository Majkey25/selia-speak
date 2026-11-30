package cz.localvoice.app

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

internal enum class MicrophoneIcon(@get:DrawableRes val drawable: Int, @get:StringRes val label: Int) {
    MICROPHONE(R.drawable.ic_mic, R.string.microphone_permission),
    WAVEFORM(R.drawable.ic_waveform, R.string.appearance_waveform),
}

internal data class AppearancePreferences(
    val theme: AppThemeMode = AppThemeMode.SYSTEM,
    val bubble: BubblePreferences = BubblePreferences(),
    val microphoneIcon: MicrophoneIcon = MicrophoneIcon.MICROPHONE,
)

@Composable
internal fun AppearanceSettings(
    appearance: AppearancePreferences,
    onPlace: () -> Unit,
    onChange: (AppearancePreferences) -> Unit,
) {
    val context = LocalContext.current
    var previewListening by remember { mutableStateOf(false) }
    var hasPosition by remember { mutableStateOf(false) }
    DisposableEffect(context) {
        val observer = UserSettings.observeMicrophoneAppearance(context) {
            hasPosition = BubbleOrientation.entries.any { UserSettings.bubblePosition(context, it) != null }
        }
        onDispose { observer.close() }
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val diameter = with(LocalDensity.current) { appearance.bubble.diameterPx(density).toDp() }
            val previewState = stringResource(if (previewListening) R.string.appearance_preview_stop else R.string.appearance_preview_ready)
            val previewAction = stringResource(R.string.appearance_preview_action,
                previewState, stringResource(appearance.microphoneIcon.label))
            Box(Modifier.size(72.dp), contentAlignment = Alignment.Center) {
                AndroidView(
                    factory = { context ->
                        BubbleView(context).apply {
                            elevation = (8 * resources.displayMetrics.density).toInt().toFloat()
                            setOnClickListener { previewListening = !previewListening }
                        }
                    },
                    modifier = Modifier.size(diameter),
                    update = { view ->
                        if (previewListening) view.showListening() else view.showReady(appearance.microphoneIcon)
                        view.applyAppearance(appearance.bubble)
                        view.contentDescription = previewAction
                    },
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(previewState, style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.appearance_preview_help), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    AppearanceChoices(R.string.appearance_theme) {
        for (mode in AppThemeMode.entries) {
            val label = when (mode) {
                AppThemeMode.SYSTEM -> R.string.appearance_system
                AppThemeMode.LIGHT -> R.string.appearance_light
                AppThemeMode.DARK -> R.string.appearance_dark
            }
            FilterChip(selected = appearance.theme == mode, onClick = { onChange(appearance.copy(theme = mode)) },
                label = { Text(stringResource(label)) })
        }
    }
    AppearanceChoices(R.string.appearance_icon) {
        for (icon in MicrophoneIcon.entries) {
            FilterChip(selected = appearance.microphoneIcon == icon, onClick = { onChange(appearance.copy(microphoneIcon = icon)) },
                label = { Text(stringResource(icon.label)) },
                leadingIcon = { Icon(painterResource(icon.drawable), null, Modifier.size(18.dp)) })
        }
    }
    val bubble = appearance.bubble
    OutlinedButton(onClick = onPlace, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Icon(painterResource(R.drawable.ic_mic), null, Modifier.size(18.dp))
        Text(stringResource(R.string.appearance_placement), Modifier.padding(start = 8.dp))
    }
    AppearanceChoices(R.string.appearance_opacity) {
        for (opacity in BubblePreferences.opacities) {
            FilterChip(selected = bubble.opacityPercent == opacity,
                onClick = { onChange(appearance.copy(bubble = bubble.copy(opacityPercent = opacity))) },
                label = { Text(stringResource(R.string.appearance_percent, opacity)) })
        }
    }
    OutlinedButton(
        onClick = {
            previewListening = false
            UserSettings.resetBubblePositions(context)
            onChange(AppearancePreferences())
        },
        enabled = appearance != AppearancePreferences() || hasPosition,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
    ) { Text(stringResource(R.string.appearance_reset)) }
}

@Composable
private fun AppearanceChoices(@StringRes label: Int, choices: @Composable () -> Unit) {
    Column {
        Text(stringResource(label), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
        FlowRow(modifier = Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) { choices() }
    }
}
