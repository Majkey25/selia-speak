package cz.localvoice.app

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import java.text.Collator
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val CloudTask.title get() = if (this == CloudTask.TRANSCRIPTION) R.string.cloud_transcription else R.string.cloud_cleanup
private val CloudTask.consent get() = if (this == CloudTask.TRANSCRIPTION) R.string.cloud_audio_consent else R.string.cloud_text_consent
private fun CloudTask.payloadDescription(profile: CloudProfile) = when {
    profile.targetLanguage != null -> R.string.cloud_contents_audio_translation
    this == CloudTask.TRANSCRIPTION -> R.string.cloud_contents_audio
    profile.shareLanguage -> R.string.cloud_contents_text_language
    else -> R.string.cloud_contents_text
}

@Composable
internal fun CloudSettingsScreen(cloudRevision: Int, openUrl: (String) -> Unit) {
    val context = LocalContext.current
    val store = remember(context) { CloudSettings(context) }
    val scope = rememberCoroutineScope()
    var version by retain { mutableIntStateOf(0) }
    var rows by remember { mutableStateOf<Map<CloudTask, CloudSettings.Metadata>>(emptyMap()) }
    var editing by retain { mutableStateOf<Pair<CloudTask, CloudSettings.Metadata>?>(null) }
    var removing by remember { mutableStateOf<Pair<CloudTask, String>?>(null) }
    var busy by retain { mutableStateOf(false) }
    var error by retain { mutableStateOf(false) }
    LaunchedEffect(store, version, cloudRevision) {
        try {
            rows = withContext(Dispatchers.IO) {
                CloudTask.entries.associateWith(store::metadata)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            error = true
        }
    }
    fun applyChange(change: () -> Unit) {
        if (busy) return
        busy = true
        error = false
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var committed = false
            try {
                withContext(Dispatchers.IO) {
                    change()
                    committed = true
                }
            } catch (e: CancellationException) {
                if (!committed) error = true
                throw e
            } catch (_: Exception) {
                error = true
            } finally {
                // Recreation may cancel the return to Main after the atomic write succeeded.
                if (committed) editing = null
                removing = null
                version++
                busy = false
            }
        }
    }
    Text(stringResource(R.string.cloud_help))
    for (task in CloudTask.entries) {
        val entry = rows[task] ?: continue
        HorizontalDivider()
        Text(stringResource(task.title), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
        if (entry.unreadable) {
            CloudWarning(stringResource(R.string.cloud_unreadable))
            OutlinedButton(onClick = { error = false; version++ }, enabled = !busy) {
                CloudActionLabel(R.string.cloud_retry_read, task)
            }
        } else {
            Text(stringResource(if (entry.active) R.string.cloud_enabled else R.string.cloud_disabled))
        }
        entry.profile?.let { profile ->
            Text(profile.baseUrl)
            Text(profile.model)
            profile.targetLanguage?.let { tag ->
                Text(stringResource(R.string.cloud_translation_language, Locale.forLanguageTag(tag)
                    .getDisplayName(LocalConfiguration.current.locales[0])))
            }
            if (entry.active) {
                Text(stringResource(task.payloadDescription(profile)))
                Text(stringResource(if (profile.askBeforeSending) R.string.cloud_ask_each_time else R.string.cloud_send_after_stop))
            }
            if (entry.active) TextButton(onClick = { applyChange { store.save(task, profile.copy(enabled = false), null, profile.revision) } }, enabled = !busy) {
                CloudActionLabel(R.string.cloud_turn_off, task)
            }
        }
        if (!entry.unreadable) OutlinedButton(onClick = { error = false; editing = task to entry }, enabled = !busy) {
            CloudActionLabel(R.string.cloud_configure, task)
        }
        if (entry.profile != null || entry.hasKey || entry.unreadable) TextButton(onClick = { error = false; removing = task to entry.profile?.revision.orEmpty() }, enabled = !busy) {
            CloudActionLabel(R.string.cloud_remove, task)
        }
    }
    if (error && editing == null && removing == null) CloudWarning(stringResource(R.string.cloud_storage_error))
    editing?.let { (task, entry) ->
        val current = rows[task]
        val changed = !busy && current?.unreadable == false && current != entry
        val warning = when {
            current?.unreadable == true -> stringResource(R.string.cloud_unreadable)
            changed -> stringResource(R.string.cloud_settings_changed)
            error -> stringResource(R.string.cloud_save_failed, stringResource(if (entry.active) R.string.cloud_enabled else R.string.cloud_disabled))
            else -> null
        }
        CloudProfileDialog(task, entry, busy, canSave = current == entry, warning, openUrl,
            onDismiss = {
                if (!busy) {
                    editing = null
                    error = false
                }
            }) { profile, key ->
            applyChange { store.save(task, profile, key, entry.profile?.revision.orEmpty()) }
        }
    }
    removing?.let { (task, revision) ->
        AlertDialog(onDismissRequest = { if (!busy) removing = null },
            title = { Text(stringResource(R.string.cloud_remove)) },
            text = { Text(stringResource(R.string.cloud_remove_confirm, stringResource(task.title))) },
            confirmButton = { TextButton(onClick = { applyChange { store.remove(task, revision) } }, enabled = !busy) { Text(stringResource(R.string.cloud_remove)) } },
            dismissButton = { TextButton(onClick = { removing = null }, enabled = !busy) { Text(stringResource(R.string.cancel)) } })
    }
}

@Composable
private fun CloudWarning(message: String) {
    Text(message, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
}

private fun Modifier.fieldError(message: String?) = if (message == null) this else semantics { error(message) }

@Composable
private fun CloudActionLabel(@StringRes action: Int, task: CloudTask) {
    val label = stringResource(action)
    val description = stringResource(R.string.action_for_subject, label, stringResource(task.title))
    Text(label, Modifier.clearAndSetSemantics { contentDescription = description })
}

@Composable
private fun CloudProfileDialog(
    task: CloudTask, entry: CloudSettings.Metadata, busy: Boolean, canSave: Boolean, warning: String?,
    openUrl: (String) -> Unit, onDismiss: () -> Unit, onSave: (CloudProfile, String?) -> Unit,
) {
    val providers = remember(task) { cloudProviders.filter { if (task == CloudTask.TRANSCRIPTION) it.supportsTranscription else it.supportsCleanup } }
    val saved = entry.profile
    val locale = LocalConfiguration.current.locales[0]
    // Keep the draft in memory during recreation. It must never enter saved instance state.
    var provider by retain { mutableStateOf(providers.firstOrNull { it.id == saved?.providerId } ?: providers.first()) }
    var url by retain { mutableStateOf(saved?.baseUrl ?: provider.baseUrl) }
    var model by retain { mutableStateOf(saved?.model.orEmpty()) }
    var key by retain { mutableStateOf("") }
    var enabled by retain { mutableStateOf(entry.active) }
    var askBeforeSending by retain { mutableStateOf(saved?.askBeforeSending ?: true) }
    var shareLanguage by retain { mutableStateOf(saved?.shareLanguage ?: false) }
    var targetLanguage by retain { mutableStateOf(saved?.targetLanguage) }
    var menu by remember { mutableStateOf(false) }
    var urlEdited by retain(provider) { mutableStateOf(false) }
    var modelEdited by retain(provider) { mutableStateOf(false) }
    val urlError = if (urlEdited && !remember(url) { validCloudEndpoint(url.trim()) })
        stringResource(R.string.cloud_invalid_url) else null
    val modelError = if (modelEdited && !validCloudModel(model.trim()))
        stringResource(R.string.cloud_invalid_model, MAX_CLOUD_MODEL_LENGTH) else null
    val keyError = if (key.isNotEmpty() && !validCloudKey(key))
        stringResource(R.string.cloud_invalid_key, MAX_CLOUD_KEY_LENGTH) else null
    val profile = remember(provider, url, model, enabled, task, askBeforeSending, shareLanguage, targetLanguage) {
        if (urlError != null || modelError != null || url.isEmpty() || model.isEmpty()) return@remember null
        try {
            CloudProfile(provider.id, url.trim(), model.trim(), enabled,
                askBeforeSending = askBeforeSending, shareLanguage = shareLanguage,
                targetLanguage = targetLanguage).validated(task)
        } catch (_: IllegalArgumentException) {
            null
        }
    }
    val retainsKey = entry.hasKey && saved != null && saved.providerId == provider.id && saved.baseUrl == profile?.baseUrl
    val canEnable = profile != null && keyError == null && (key.isNotEmpty() || retainsKey)
    AlertDialog(onDismissRequest = onDismiss, properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text(stringResource(task.title)) },
        text = {
            val scroll = rememberScrollState()
            val focus = LocalFocusManager.current
            Column(Modifier.verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (warning != null) {
                    CloudWarning(warning)
                    LaunchedEffect(warning) {
                        focus.clearFocus()
                        scroll.scrollTo(0)
                    }
                }
                Column {
                    OutlinedButton(onClick = { menu = true }, enabled = !busy) {
                        Text(stringResource(R.string.cloud_provider, if (provider.id == "custom") stringResource(R.string.cloud_custom) else provider.label))
                    }
                    DropdownMenu(menu, { menu = false }) {
                        providers.forEach { option ->
                            DropdownMenuItem(text = { Text(if (option.id == "custom") stringResource(R.string.cloud_custom) else option.label) },
                                onClick = {
                                    if (option != provider) {
                                        provider = option
                                        url = option.baseUrl
                                        key = ""
                                        model = option.liveModel?.id.orEmpty()
                                        targetLanguage = if (option.liveModel == GeminiLiveModel.TRANSLATION) {
                                            locale.language.takeIf { it in GeminiLiveModel.targetLanguages } ?: "en"
                                        } else null
                                        enabled = false
                                        askBeforeSending = true
                                        shareLanguage = false
                                    }
                                    menu = false
                                })
                        }
                    }
                }
                if (provider.id == "custom") OutlinedTextField(url, {
                    if (url != it) {
                        urlEdited = true
                        enabled = false
                        key = ""
                        url = it
                        askBeforeSending = true
                        shareLanguage = false
                    }
                }, Modifier.fillMaxWidth().fieldError(urlError), enabled = !busy, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    isError = urlError != null,
                    supportingText = urlError?.let { { CloudWarning(it) } },
                    label = { Text(stringResource(R.string.cloud_url)) })
                else Text(url)
                val liveModel = provider.liveModel
                if (liveModel == null) {
                    OutlinedTextField(model, {
                        if (model != it) {
                            modelEdited = true
                            enabled = false
                            model = it
                        }
                    }, Modifier.fillMaxWidth().fieldError(modelError), enabled = !busy, singleLine = true,
                        isError = modelError != null,
                        supportingText = modelError?.let { { CloudWarning(it) } },
                        label = { Text(stringResource(R.string.cloud_model)) })
                } else {
                    Text(stringResource(R.string.cloud_gemini_free_limit, liveModel.publishedFreeTokensPerMinute),
                        style = MaterialTheme.typography.bodySmall)
                    Text(stringResource(R.string.cloud_gemini_free_data), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { openUrl("https://aistudio.google.com/rate-limit") }, enabled = !busy) {
                        Text(stringResource(R.string.cloud_gemini_project_quota))
                    }
                }
                targetLanguage?.let { target ->
                    TranslationLanguageMenu(locale, target, !busy) { targetLanguage = it }
                }
                // Prevent the text field's own editor state from entering the activity's saved-state bundle.
                CompositionLocalProvider(LocalSaveableStateRegistry provides null) {
                    OutlinedTextField(key, { if (key != it) { enabled = false; key = it } },
                        Modifier.fillMaxWidth().fieldError(keyError), enabled = !busy, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                        isError = keyError != null,
                        supportingText = keyError?.let { { CloudWarning(it) } },
                        label = { Text(stringResource(if (retainsKey) R.string.cloud_key_replace else R.string.cloud_key)) })
                }
                CloudPermissionSwitch(stringResource(task.consent), enabled, !busy && (enabled || canEnable)) { enabled = it }
                CloudPermissionSwitch(stringResource(R.string.cloud_ask_each_time), askBeforeSending, !busy) {
                    askBeforeSending = it
                }
                if (task == CloudTask.CLEANUP) {
                    CloudPermissionSwitch(stringResource(R.string.cloud_share_language), shareLanguage, !busy) {
                        shareLanguage = it
                    }
                }
                if (enabled && profile != null) {
                    Text(stringResource(task.payloadDescription(profile)), style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = { TextButton(onClick = { profile?.let { onSave(it, key.takeIf(String::isNotEmpty)) } },
            enabled = !busy && canSave && keyError == null && profile != null && (!enabled || canEnable)) { Text(stringResource(R.string.cloud_save)) } },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text(stringResource(R.string.cancel)) } })
}

@Composable
private fun TranslationLanguageMenu(locale: Locale, target: String, enabled: Boolean, onSelect: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val options = remember(locale) {
        val collator = Collator.getInstance(locale)
        GeminiLiveModel.targetLanguages.map { it to Locale.forLanguageTag(it).getDisplayName(locale) }
            .sortedWith { a, b -> collator.compare(a.second, b.second) }
    }
    Column {
        OutlinedButton(onClick = { expanded = true }, enabled = enabled) {
            Text(stringResource(R.string.cloud_translation_language, options.first { it.first == target }.second))
        }
        DropdownMenu(expanded, { expanded = false }) {
            options.forEach { (tag, name) ->
                DropdownMenuItem(text = { Text(name) }, onClick = {
                    onSelect(tag)
                    expanded = false
                })
            }
        }
    }
}

@Composable
private fun CloudPermissionSwitch(label: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, Modifier.weight(1f))
        Switch(checked, null, enabled = enabled)
    }
}
