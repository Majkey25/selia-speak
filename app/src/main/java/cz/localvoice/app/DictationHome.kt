package cz.localvoice.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@Composable
internal fun DictationStatus(state: DictationReadiness, processing: String?) {
    val step = state.step
    val ready = step == DictationStep.READY
    val colors = MaterialTheme.colorScheme
    if (state.completed < 3 && step != DictationStep.CLOUD) {
        Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.setup_progress, state.completed),
                style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
            LinearProgressIndicator(progress = { state.completed / 3f }, modifier = Modifier.fillMaxWidth())
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(painterResource(if (ready) R.drawable.ic_check else step.icon), null, Modifier.size(24.dp),
            tint = if (ready) colors.secondary else colors.primary)
        Text(stringResource(step.title), Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.headlineSmall)
    }
    if (ready && processing != null) {
        Text(processing, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    }
    Text(stringResource(step.detail))
}

@Composable
internal fun FirstSpeechModel(
    language: String?,
    model: ModelSpec?,
    installed: Boolean,
    progress: ModelDownloads.Progress?,
    partial: Long?,
    error: String?,
    enabled: Boolean,
    formatSize: (Long) -> String,
    onLanguage: () -> Unit,
    onDownload: (ModelSpec) -> Unit,
    onCancel: (ModelSpec) -> Unit,
    onSelect: (ModelSpec) -> Unit,
    onBrowse: () -> Unit,
) {
    OutlinedButton(onClick = onLanguage, enabled = enabled && progress == null,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Icon(painterResource(R.drawable.ic_language), null, Modifier.size(18.dp))
        Text(if (language == null) stringResource(R.string.choose_language)
            else stringResource(R.string.setup_language, language), Modifier.padding(start = 8.dp))
    }
    if (model != null) {
        Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(if (installed) R.string.setup_installed else R.string.setup_smallest),
                    style = MaterialTheme.typography.labelLarge)
                Text(model.name, style = MaterialTheme.typography.titleMedium)
                val mode = when {
                    model.streaming -> R.string.streaming_filter
                    model.directLivePreview -> R.string.mode_phrase_preview
                    else -> R.string.mode_after_stop
                }
                Text(listOfNotNull(
                    stringResource(mode),
                    if (model.manualLanguage) null else stringResource(R.string.automatic_language),
                    model.license,
                ).joinToString(" · "), style = MaterialTheme.typography.bodySmall)
            }
        }
        if (error != null) Text(error, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            color = MaterialTheme.colorScheme.error)
        if (progress != null) {
            LinearProgressIndicator(progress = { progress.fraction }, modifier = Modifier.fillMaxWidth())
            Text(stringResource(R.string.download_progress, formatSize(progress.complete), formatSize(progress.total)))
            OutlinedButton(onClick = { onCancel(model) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(stringResource(R.string.cancel_download))
            }
        } else {
            if (!installed && partial != null) {
                Text(stringResource(R.string.partial_download, formatSize(partial), formatSize(model.totalBytes)))
            }
            Button(onClick = { if (installed) onSelect(model) else onDownload(model) }, enabled = enabled,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Icon(painterResource(if (installed) R.drawable.ic_check else R.drawable.ic_download), null, Modifier.size(18.dp))
                val action = when {
                    installed -> stringResource(R.string.setup_use_model)
                    partial != null -> stringResource(R.string.resume_download)
                    else -> stringResource(R.string.setup_download, formatSize(model.totalBytes))
                }
                Text(action, Modifier.padding(start = 8.dp))
            }
        }
    }
    TextButton(onClick = onBrowse, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(stringResource(R.string.choose_model))
    }
}
