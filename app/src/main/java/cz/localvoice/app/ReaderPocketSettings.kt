package cz.localvoice.app

import android.content.ContentResolver
import android.net.Uri
import android.os.CancellationSignal
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

private suspend fun ContentResolver.importPocket(
    store: PocketStore, uri: Uri, language: String,
): LocalVoicePack = coroutineScope {
    require(uri.scheme == ContentResolver.SCHEME_CONTENT)
    // A provider can block in a binder call or stream read despite a thread interrupt.
    val signal = CancellationSignal()
    val stream = AtomicReference<InputStream?>()
    val closer = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
        try {
            awaitCancellation()
        } finally {
            if (!this@coroutineScope.isActive) {
                signal.cancel()
                try { stream.get()?.close() } catch (_: IOException) { /* Already closing. */ }
            }
        }
    }
    try {
        runInterruptible(Dispatchers.IO) {
            val column = OpenableColumns.DISPLAY_NAME
            val label = query(uri, arrayOf(column), null, null, null, signal)?.use {
                if (it.moveToFirst()) it.getString(it.getColumnIndexOrThrow(column)) else null
            }
            openAssetFileDescriptor(uri, "r", signal)?.use { descriptor ->
                descriptor.createInputStream().use { input ->
                    stream.set(input)
                    signal.throwIfCanceled()
                    store.install(input, label.orEmpty(), language)
                }
            } ?: throw IOException()
        }
    } finally {
        stream.set(null)
        closer.cancel()
    }
}

@Composable
internal fun ReaderPocketSettings(
    packs: List<LocalVoicePack>,
    language: String,
    config: ReaderConfig,
    idle: Boolean,
    onChange: (Boolean) -> Unit,
    onUpdate: () -> Unit,
    onSelect: (LocalVoicePack) -> Unit,
    onClear: () -> Unit,
) {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val scope = rememberCoroutineScope()
    val store = remember(context) { PocketStore(context) }
    val select by rememberUpdatedState(onSelect)
    var error by remember { mutableStateOf<Int?>(null) }
    var importing by remember { mutableStateOf<Job?>(null) }
    var confirm by remember { mutableStateOf<LocalVoicePack?>(null) }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        onChange(true)
        error = null
        importing = scope.launch {
            try {
                val pack = context.contentResolver.importPocket(store, uri, language)
                select(pack)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = when (e) {
                    is MissingPocketModel -> R.string.pocket_model_required
                    is IllegalArgumentException, is ZipException, is EOFException -> R.string.pocket_invalid
                    else -> R.string.pocket_inaccessible
                }
            } finally {
                importing = null
                onChange(false)
                onUpdate()
            }
        }
    }

    ReaderDetail(stringResource(R.string.pocket_help))
    if (importing != null) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        TextButton(onClick = { importing?.cancel() }) { Text(stringResource(R.string.cancel)) }
    } else {
        OutlinedButton(
            onClick = {
                try {
                    open.launch(arrayOf("*/*"))
                } catch (_: android.content.ActivityNotFoundException) {
                    error = R.string.pocket_inaccessible
                }
            },
            enabled = idle,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) { Text(stringResource(R.string.pocket_add)) }
    }
    error?.let { ReaderWarning(stringResource(it)) }

    for (pack in packs.filter { language in it.languages }) {
        val active = pack.id == config.packId && config.language == language
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).heightIn(min = 48.dp)
                    .selectable(active, role = Role.RadioButton, enabled = idle, onClick = { onSelect(pack) }),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                RadioButton(active, onClick = null, enabled = idle)
                Column {
                    Text(pack.name)
                    ReaderDetail(pack.languages.joinToString(" · ") { readerLanguageName(it, locale) })
                }
            }
            val remove = stringResource(R.string.pocket_remove_label, pack.name)
            TextButton(onClick = { confirm = pack }, enabled = idle,
                modifier = Modifier.semantics { contentDescription = remove }) {
                Text(stringResource(R.string.remove_model))
            }
        }
    }

    confirm?.let { pack ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(stringResource(R.string.reader_settings_remove, pack.name)) },
            text = { Text(stringResource(if (pack.id == config.packId) R.string.pocket_remove_active else R.string.pocket_remove)) },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text(stringResource(R.string.cancel)) } },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    if (ReaderPlayback.busy) {
                        error = R.string.reader_settings_remove_error
                        return@TextButton
                    }
                    error = null
                    // Clear consent before the first suspension. Navigating away cannot leave
                    // an enabled reader referring to a voice that has already been removed.
                    if (pack.id == config.packId) onClear()
                    onChange(true)
                    scope.launch {
                        try {
                            runInterruptible(Dispatchers.IO) { store.remove(pack) }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            error = R.string.reader_settings_remove_error
                        } finally {
                            onChange(false)
                            onUpdate()
                        }
                    }
                }) { Text(stringResource(R.string.remove_model)) }
            },
        )
    }
}
