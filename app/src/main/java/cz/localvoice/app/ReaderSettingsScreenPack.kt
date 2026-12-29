package cz.localvoice.app

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal enum class ReaderPackState { AVAILABLE, PARTIAL, INSTALLED, UNREADABLE }

@Composable
internal fun ReaderPackCard(
    pack: LocalVoicePack, state: ReaderPackState?, idle: Boolean, tags: List<String>, config: ReaderConfig,
    requiredByProfile: Boolean,
    transfers: ReaderTransfers,
    onSelect: (String, Int) -> Unit, onStart: (removing: Boolean) -> Unit, onFinish: () -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val locale = LocalConfiguration.current.locales[0]
    val scope = rememberCoroutineScope()
    val inUse = config.packId == pack.id
    val partial = state == ReaderPackState.PARTIAL
    val pocket = PocketCatalog.contains(pack)
    var chosen by remember(pack.id) { mutableStateOf(0) }
    var job by remember { mutableStateOf<Job?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf(false) }
    var details by remember { mutableStateOf(false) }
    fun size(bytes: Long) = String.format(locale, "%.1f MB", bytes / 1_000_000.0)
    fun change(removing: Boolean) {
        if (!idle || job != null) return
        if (removing && inUse && ReaderPlayback.busy) {
            error = resources.getString(R.string.reader_settings_remove_error)
            return
        }
        onStart(removing)
        error = null
        if (!removing) {
            transfers.install(context, pack, chosen, config)
            return
        }
        job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                LocalVoices.remove(context, pack)
                if (transfers.packId == pack.id) transfers.clearFailure()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error = resources.getString(R.string.reader_settings_remove_error)
            } finally {
                job = null
                onFinish()
            }
        }
        job?.start()
    }

    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(pack.name, style = MaterialTheme.typography.titleMedium)
            ReaderDetail("${size(pack.bytes)} · ${pack.license}")
            if (pack.id == LocalVoicesCatalog.SUPERTONIC_3_ID) {
                ReaderDetail(stringResource(R.string.reader_settings_license_restrictions))
            }
            val uri = LocalUriHandler.current
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { details = !details }) {
                    Text(if (details) stringResource(R.string.reader_settings_hide_details)
                        else stringResource(R.string.reader_settings_details, pack.languages.size, pack.speakers.size))
                }
                for ((label, url) in listOf(R.string.reader_settings_source to pack.source,
                    R.string.reader_settings_license to pack.licenseUrl)) {
                    TextButton(onClick = {
                        try {
                            uri.openUri(url)
                        } catch (_: RuntimeException) {
                            error = url
                        }
                    }) {
                        Icon(painterResource(R.drawable.ic_external), null, Modifier.size(18.dp))
                        PackAction(label, pack.name)
                    }
                }
            }
            ExpandDetails(details, 0.dp) {
                ReaderDetail(pack.languages.joinToString { readerLanguageName(it, locale) })
                ReaderDetail(pack.speakers.joinToString())
            }
            when {
                job != null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                state == ReaderPackState.UNREADABLE -> {
                    ReaderWarning(stringResource(R.string.reader_settings_storage_error))
                    TextButton(onClick = onFinish, enabled = idle) { PackAction(R.string.cloud_retry_read, pack.name) }
                }
                transfers.busy && transfers.packId == pack.id -> {
                    val (current, total) = transfers.progress ?: (0L to pack.bytes)
                    LinearProgressIndicator(progress = { (current.toFloat() / total.coerceAtLeast(1)).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth())
                    ReaderDetail(stringResource(R.string.download_progress, size(current), size(total)))
                    ReaderDetail(stringResource(R.string.reader_settings_keep_open))
                    TextButton(onClick = { transfers.cancel() }) { PackAction(R.string.cancel_download, pack.name) }
                }
                state == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                state == ReaderPackState.INSTALLED -> {
                    val selected = config.takeIf { inUse && it.language in tags && it.speaker in pack.speakers.indices }
                    var variant by remember(tags) { mutableStateOf(locale.toLanguageTag().takeIf { it in tags } ?: tags.first()) }
                    val language = selected?.language ?: variant
                    if (tags.size > 1) FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (tag in tags) FilterChip(enabled = idle, selected = language == tag, onClick = {
                            variant = tag
                            if (selected != null) onSelect(tag, selected.speaker)
                        }, label = { Text(readerLanguageName(tag, locale)) })
                    }
                    ReaderVoiceChoices(pack.speakers, selected?.speaker, idle, { onSelect(language, it) }) {
                        PackAction(R.string.reader_settings_speaker, pack.name)
                    }
                    if (requiredByProfile) ReaderDetail(stringResource(R.string.pocket_in_use))
                    else TextButton(onClick = { confirm = true }, enabled = idle) { PackAction(R.string.remove_model, pack.name) }
                }
                else -> {
                    if (pocket) {
                        if (pack.speakers.size == 1) Text(pack.speakers.single())
                        else ReaderVoiceChoices(pack.speakers, chosen, idle, { chosen = it }) {
                            PackAction(R.string.reader_settings_speaker, pack.name)
                        }
                    }
                    OutlinedButton(onClick = { change(false) }, enabled = idle, modifier = Modifier.fillMaxWidth()) {
                        PackAction(when {
                            pocket && partial -> R.string.pocket_resume
                            pocket -> R.string.pocket_download
                            partial -> R.string.resume_download
                            else -> R.string.download_model
                        }, pack.name)
                    }
                    if (partial && !requiredByProfile) TextButton(onClick = { confirm = true }, enabled = idle) {
                        PackAction(R.string.discard_download, pack.name)
                    }
                }
            }
            error?.let { ReaderWarning(it) }
            if (transfers.packId == pack.id) transfers.failure?.let {
                ReaderWarning(stringResource(it, pack.name, (transfers.missingBytes + 999_999L) / 1_000_000L))
            }
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false }, modifier = Modifier.dialogEntrance(),
        title = { Text(stringResource(R.string.reader_settings_remove, pack.name)) },
        text = { Text(stringResource(if (inUse) R.string.reader_settings_remove_current else R.string.reader_settings_remove_info)) },
        confirmButton = { TextButton(onClick = { confirm = false; change(true) }) {
            Text(stringResource(if (partial) R.string.discard_download else R.string.remove_model))
        } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun PackAction(@StringRes action: Int, name: String) {
    val label = stringResource(action)
    val description = stringResource(R.string.action_for_subject, label, name)
    Text(label, Modifier.clearAndSetSemantics { contentDescription = description })
}
