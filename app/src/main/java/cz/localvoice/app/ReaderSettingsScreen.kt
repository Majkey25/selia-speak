package cz.localvoice.app

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import java.text.NumberFormat
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

@Composable
internal fun ReaderSettingsScreen(transfers: ReaderTransfers, onAccess: () -> Unit, accessReady: Boolean) {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var config by remember(context) { mutableStateOf(ReaderSettings.load(context)) }
    var android by remember { mutableStateOf<List<ReaderVoice>?>(null) }
    var library by remember { mutableStateOf<Map<String, ReaderPackState>?>(null) }
    var imports by remember { mutableStateOf<List<LocalVoicePack>?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    var pendingChoice by remember { mutableStateOf<ReaderConfig?>(null) }
    val changing = pendingChoice != null || transfers.busy
    var filter by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            config = ReaderSettings.load(context)
            android = null
            android = ReaderPlayback.voices(context)
        }
    }
    LaunchedEffect(revision, transfers.revision) {
        library = null
        config = ReaderSettings.load(context)
        if (transfers.consumeImport(config.packId)) filter = null
        imports = withContext(Dispatchers.IO) {
            try {
                PocketStore(context).list()
            } catch (_: java.io.IOException) {
                null
            } catch (_: IllegalStateException) {
                null
            }
        }
        library = withContext(Dispatchers.IO) {
            LocalVoices.downloadable.associate { pack ->
                pack.id to try {
                    when {
                        LocalVoices.installed(context, pack) -> ReaderPackState.INSTALLED
                        LocalVoices.hasPartial(context, pack) -> ReaderPackState.PARTIAL
                        else -> ReaderPackState.AVAILABLE
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    ReaderPackState.UNREADABLE
                }
            }
        }
    }
    fun save(next: ReaderConfig) {
        val current = ReaderSettings.load(context)
        if (current == config) {
            ReaderSettings.save(context, next)
            config = next
        } else {
            config = current
        }
    }
    fun clearRemovedVoice(id: String) {
        config = ReaderSettings.load(context)
        if (config.packId == id) save(ReaderConfig(speed = config.speed))
    }
    fun selectLocal(option: LocalVoicePack, language: String, speaker: Int) {
        config = ReaderSettings.selectLocal(context, pendingChoice ?: config, option.id, language, speaker)
    }
    val pack = (LocalVoices.downloadable + imports.orEmpty()).firstOrNull {
        it.id == config.packId && (it.isImported || library?.get(it.id) == ReaderPackState.INSTALLED) &&
            (it.requiredPackId == null || library?.get(it.requiredPackId) == ReaderPackState.INSTALLED) &&
            config.language in it.languages && config.speaker in it.speakers.indices
    }
    val voice = android?.firstOrNull { it.id == config.nativeVoice && it.language == config.language }
    val activeName = if (pack != null) "${pack.name} · ${pack.speakers[config.speaker]}" else voice?.name
    ReaderSwitch(config.enabled, activeName != null, accessReady, onAccess) { enabled ->
        // Even a stale screen can turn reading off, never opt a new voice in.
        if (!enabled) config = ReaderSettings.load(context)
        save(config.copy(enabled = enabled))
    }
    if (activeName == null && (config.packId != null && library != null || config.nativeVoice != null && android != null)) {
        ReaderWarning(stringResource(R.string.reader_settings_missing))
    }
    if (activeName != null) {
        ReaderPreview(config, activeName, pack) { save(config.copy(speed = it)) }
        HorizontalDivider()
    }

    val languages = remember(android, locale) {
        readerLanguages(LocalVoices.downloadable.flatMap { it.languages } + android.orEmpty().map { it.language } +
            locale.language, locale)
    }
    val selectedLanguage = Locale.forLanguageTag(config.language).language
    val current = languages.firstOrNull { it.code == (filter ?: selectedLanguage) }
        ?: languages.firstOrNull { it.code == locale.language } ?: languages.firstOrNull() ?: return
    ReaderLanguageFilter(languages, current, enabled = !changing) { filter = it }

    @Composable
    fun download(option: LocalVoicePack, tags: List<String>) = key(option.id) {
        ReaderPackCard(
            option, library?.get(option.id), !changing, tags, config,
            requiredByProfile = imports.orEmpty().any { it.requiredPackId == option.id },
            transfers = transfers,
            onSelect = { tag, speaker -> selectLocal(option, tag, speaker) },
            onStart = { removing ->
                // Removing the current voice must not switch filters and dispose its operation.
                filter = current.code
                if (removing) {
                    pendingChoice = config
                    clearRemovedVoice(option.id)
                }
            },
            onFinish = { pendingChoice = null; library = null; revision++ },
        )
    }

    val pocket = PocketCatalog.forLanguage(current.code)
    if (pocket != null) {
        download(pocket, pocket.languages)
    }
    ReaderHeading(R.string.pocket_title)
    if (imports == null && library != null) ReaderWarning(stringResource(R.string.pocket_inaccessible))
    ReaderPocketSettings(imports.orEmpty(), current.code, config, !changing && imports != null,
        transfers = transfers,
        onChange = { pendingChoice = if (it) config else null },
        onUpdate = { revision++ },
        onSelect = { option ->
            val language = current.code.takeIf { it in option.languages } ?: option.languages.first()
            filter = language
            selectLocal(option, language, 0)
        },
        onClear = ::clearRemovedVoice)
    HorizontalDivider()
    ReaderHeading(R.string.reader_settings_android)
    val matching = remember(android, current) {
        android?.filter { Locale.forLanguageTag(it.language).language == current.code }
    }
    ReaderAndroidVoices(matching, voice, config.enabled && config.packId != null, enabled = !changing) { option ->
        save(config.copy(language = option.language, nativeVoice = option.id, packId = null, speaker = 0))
    }
    HorizontalDivider()
    ReaderHeading(R.string.reader_settings_packs)
    val packs = remember(current.code) {
        LocalVoices.all.mapNotNull { option ->
            val tags = option.languages.filter { Locale.forLanguageTag(it).language == current.code }
            if (tags.isEmpty()) null else option to tags
        }
    }
    if (packs.isEmpty()) ReaderDetail(stringResource(R.string.reader_settings_no_packs))
    for ((option, tags) in packs) download(option, tags)
    if (activeName == null) {
        HorizontalDivider()
        ReaderSpeed(config.speed) { save(config.copy(speed = it)) }
    }
}

@Composable
internal fun ReaderAndroidVoices(
    voices: List<ReaderVoice>?, current: ReaderVoice?, needsConsent: Boolean, enabled: Boolean = true,
    onSelect: (ReaderVoice) -> Unit,
) {
    if (voices.isNullOrEmpty()) {
        ReaderDetail(stringResource(if (voices == null) R.string.reader_settings_loading else R.string.reader_settings_no_android))
        return
    }
    val locale = LocalConfiguration.current.locales[0]
    val names = remember(voices, locale) { voices.map { "${readerLanguageName(it.language, locale)} · ${it.name}" } }
    var pending by remember(voices) { mutableStateOf<ReaderVoice?>(null) }
    ReaderDetail(stringResource(R.string.reader_settings_android_help))
    ReaderVoiceChoices(names, voices.indexOfFirst { it == current }.takeIf { it >= 0 }, enabled, onSelect = { index ->
        if (needsConsent) pending = voices[index] else onSelect(voices[index])
    }) { Text(stringResource(R.string.reader_settings_choose_android)) }
    pending?.let { voice ->
        AlertDialog(onDismissRequest = { pending = null }, modifier = Modifier.dialogEntrance(),
            title = { Text(stringResource(R.string.reader_settings_switch_android)) },
            text = { Text(stringResource(R.string.reader_settings_engine_consent, voice.name),
                Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton(onClick = { pending = null; onSelect(voice) }) {
                Text(stringResource(R.string.reader_settings_use_android))
            } },
            dismissButton = { TextButton(onClick = { pending = null }) { Text(stringResource(R.string.cancel)) } })
    }
}

@Composable
internal fun ReaderSwitch(
    enabled: Boolean, hasVoice: Boolean, accessReady: Boolean, onAccess: () -> Unit, onChange: (Boolean) -> Unit,
) {
    var confirm by remember { mutableStateOf(false) }
    val canChange = enabled || hasVoice
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .toggleable(enabled, enabled = canChange, role = Role.Switch) {
            if (it) confirm = true else onChange(false)
        }, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.reader_settings_switch), style = MaterialTheme.typography.titleMedium)
            ReaderDetail(stringResource(if (hasVoice) R.string.reader_settings_usage else R.string.reader_settings_select_first))
        }
        Switch(enabled, onCheckedChange = null, enabled = canChange)
    }
    if (enabled && !accessReady) OutlinedButton(onClick = onAccess) {
        Text(stringResource(R.string.reader_settings_access))
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false }, modifier = Modifier.dialogEntrance(),
        title = { Text(stringResource(R.string.reader_settings_consent_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.reader_settings_consent_access))
                Text(stringResource(R.string.reader_settings_consent_bounds))
                Text(stringResource(R.string.reader_settings_consent_privacy))
                Text(stringResource(R.string.reader_settings_consent_voice))
            }
        },
        confirmButton = {
            TextButton(onClick = { confirm = false; onChange(true) }, enabled = hasVoice) {
                Text(stringResource(R.string.reader_settings_agree))
            }
        },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun ReaderSpeed(speed: Float, onSpeed: (Float) -> Unit) {
    val locale = LocalConfiguration.current.locales[0]
    val numbers = remember(locale) { NumberFormat.getNumberInstance(locale) }
    ReaderHeading(R.string.reader_settings_speed)
    FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (rate in listOf(0.75f, 1f, 1.25f, 1.5f)) {
            FilterChip(selected = speed == rate, onClick = { onSpeed(rate) },
                label = { Text(stringResource(R.string.reader_settings_rate, numbers.format(rate))) })
        }
    }
}

@Composable
private fun ReaderPreview(config: ReaderConfig, name: String, pack: LocalVoicePack?, onSpeed: (Float) -> Unit) {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    Text(stringResource(R.string.reader_settings_selected, readerLanguageName(config.language, locale), name))
    ReaderSpeed(config.speed, onSpeed)
    var playing by remember(config, name) { mutableStateOf(false) }
    var failed by remember(config, name) { mutableStateOf(false) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    if (playing) {
        DisposableEffect(lifecycle) {
            val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_PAUSE) playing = false }
            lifecycle.addObserver(observer)
            onDispose { lifecycle.removeObserver(observer) }
        }
        LaunchedEffect(config) {
            try {
                check(ReaderPlayback.awaitIdle())
                ReaderPlayback.speak(context, readerSample(config.language), config.language, config.nativeVoice,
                    pack, config.speaker, config.speed)
            } catch (e: CancellationException) {
                ensureActive()
            } catch (_: Exception) {
                failed = true
            }
            playing = false
        }
    }
    Button(onClick = { failed = false; playing = !playing }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Icon(painterResource(if (playing) R.drawable.ic_stop else R.drawable.ic_play), null, Modifier.size(18.dp))
        Text(stringResource(if (playing) R.string.reader_settings_stop else R.string.reader_settings_play),
            Modifier.padding(start = 8.dp))
    }
    if (failed) ReaderWarning(stringResource(R.string.reader_settings_play_error))
}

@Composable
internal fun ReaderVoiceChoices(
    names: List<String>, current: Int?, enabled: Boolean, onSelect: (Int) -> Unit, prompt: @Composable () -> Unit,
) {
    if (names.size == 1) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .selectable(current == 0, enabled = enabled, role = Role.RadioButton, onClick = { onSelect(0) }),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            RadioButton(current == 0, onClick = null, enabled = enabled)
            Text(names.single())
        }
        return
    }
    var menu by remember(enabled) { mutableStateOf(false) }
    Column {
        OutlinedButton(enabled = enabled, onClick = { menu = true }, modifier = Modifier.fillMaxWidth()) {
            if (current == null) prompt() else Text(stringResource(R.string.reader_settings_current_speaker, names[current]))
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            names.forEachIndexed { index, name ->
                DropdownMenuItem(text = { Text(name) }, modifier = Modifier.semantics { selected = index == current },
                    onClick = { menu = false; onSelect(index) })
            }
        }
    }
}

@Composable
private fun ReaderHeading(@StringRes title: Int) {
    Text(stringResource(title), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
}

@Composable
internal fun ReaderDetail(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun ReaderWarning(text: String) {
    Text(text, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
}
