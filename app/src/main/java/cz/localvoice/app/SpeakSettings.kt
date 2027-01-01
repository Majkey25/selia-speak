package cz.localvoice.app

import android.content.Context
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.StringReader
import org.json.JSONObject

data class SpeakConfig(
    val activeModelId: String? = null,
    val language: String? = null,
    val enabled: Boolean = false,
    val livePreview: Boolean = true,
    val semanticEnabled: Boolean = false,
    val routingEnabled: Boolean = false,
    val detectorModelId: String? = null,
    val routes: Map<String, String> = emptyMap(),
    val semanticModelId: String = ModelCatalog.DEFAULT_SEMANTIC_MODEL_ID,
    val routingAutomaticFallback: Boolean = false,
    val routingFallbackModelId: String? = null,
    val routingFallbackOnLanguageChange: Boolean = false,
    val correctionCue: String? = null,
    val spokenLineBreaks: Boolean = false,
    val writingTools: Boolean = false,
) {
    internal fun hasStreamingRoute(isInstalled: (ModelSpec) -> Boolean): Boolean =
        routes.values.any { id -> ModelCatalog.byId(id)?.let { it.streaming && isInstalled(it) } == true }

    internal fun hasLivePreviewRoute(isInstalled: (ModelSpec) -> Boolean): Boolean {
        if (routes.values.any { id -> ModelCatalog.byId(id)?.let { it.directLivePreview && isInstalled(it) } == true }) return true
        if (!routingAutomaticFallback || detectorModelId != ModelCatalog.VOXLINGUA_MODEL_ID) return false
        val fallback = SpeakSettings.automaticFallbackModel(this) ?: return false
        return fallback.id == ModelCatalog.ORUKEET_MODEL_ID && isInstalled(fallback) &&
            ModelCatalog.byId(detectorModelId)?.let(isInstalled) == true
    }

    fun references(modelId: String): Boolean = activeModelId == modelId || detectorModelId == modelId ||
        modelId in routes.values || (semanticEnabled || writingTools) && semanticModelId == modelId ||
        usesRoutingFallback && routingFallbackModelId == modelId

    internal val usesRoutingFallback: Boolean get() = routingAutomaticFallback || routingFallbackOnLanguageChange

    internal val usesDefaultRoutingFallback: Boolean
        get() = usesRoutingFallback && (routingFallbackModelId == null || routingFallbackModelId == activeModelId)

    internal val requiresDefaultModelFiles: Boolean get() = !routingEnabled || usesDefaultRoutingFallback
}

internal class MissingLanguageRouteException(
    val detectedLanguage: String?,
    val configuredModelId: String?,
    val fallbackModelId: String? = null,
) : IllegalStateException("No installed model is configured for the detected language")

internal class DictationSettingsChangedException :
    IllegalStateException("The displayed dictation settings have changed")

internal class InvalidDictationSettingsException :
    IllegalArgumentException("Invalid saved dictation settings")

internal data class CzechEnglishPreset(
    val czech: ModelSpec,
    val english: ModelSpec,
    val detector: ModelSpec,
) {
    val routes: Map<String, String> get() = mapOf("cs" to czech.id, "en" to english.id)
}

object SpeakSettings {
    internal const val PREFERENCES = "selia_speak"
    internal const val CONFIGURATION_KEY = "configuration_v1"
    private const val MAX_CONFIGURATION_CHARS = 524_288
    private val preferredBilingualModels = mapOf(
        "cs" to listOf(ModelCatalog.ORUKEET_MODEL_ID, ModelCatalog.PARAKEET_V3_MODEL_ID),
        // Parakeet v2 had 25 word edits in 260 words through the Huawei microphone; Zipformer had 103.
        "en" to listOf(ModelCatalog.PARAKEET_V2_MODEL_ID, "zipformer-en-streaming"),
    )

    fun load(context: Context): SpeakConfig = try {
        val raw = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).getString(CONFIGURATION_KEY, null)
        raw?.let(::decode) ?: SpeakConfig()
    } catch (_: Exception) {
        throw InvalidDictationSettingsException()
    }

    private fun decode(raw: String): SpeakConfig {
        require(raw.length <= MAX_CONFIGURATION_CHARS) { "Saved dictation settings are too large" }
        return JsonReader(StringReader(raw)).use { reader ->
            reader.strictness = Strictness.STRICT
            reader.beginObject()
            val seen = mutableSetOf<String>()
            // Version 1 originally had one cleanup model and no selection field.
            var config = SpeakConfig(semanticModelId = "qwen3-06b-editing")
            while (reader.hasNext()) {
                val field = reader.nextName()
                require(seen.add(field)) { "Duplicate saved setting" }
                config = when (field) {
                    "version" -> { require(reader.peek() == JsonToken.NUMBER && reader.nextInt() == 1); config }
                    "active_model" -> config.copy(activeModelId = reader.nullableSetting())
                    "language" -> config.copy(language = reader.nullableSetting())
                    "enabled" -> config.copy(enabled = reader.booleanSetting())
                    "live_preview" -> config.copy(livePreview = reader.booleanSetting())
                    "semantic_editing" -> config.copy(semanticEnabled = reader.booleanSetting())
                    "semantic_model" -> config.copy(semanticModelId = requireNotNull(reader.nullableSetting()))
                    "correction_cue" -> config.copy(correctionCue = reader.nullableSetting())
                    "spoken_line_breaks" -> config.copy(spokenLineBreaks = reader.booleanSetting())
                    "writing_tools" -> config.copy(writingTools = reader.booleanSetting())
                    "routing_enabled" -> config.copy(routingEnabled = reader.booleanSetting())
                    "routing_automatic_fallback" -> config.copy(routingAutomaticFallback = reader.booleanSetting())
                    "routing_fallback_on_language_change" -> config.copy(routingFallbackOnLanguageChange = reader.booleanSetting())
                    "routing_fallback_model" -> config.copy(routingFallbackModelId = reader.nullableSetting())
                    "detector_model" -> config.copy(detectorModelId = reader.nullableSetting())
                    "routes" -> {
                        reader.beginObject()
                        val routes = mutableMapOf<String, String>()
                        while (reader.hasNext()) {
                            require(routes.size < ModelCatalog.languages.size)
                            val language = reader.nextName()
                            require(language in ModelCatalog.languages && language !in routes)
                            routes[language] = requireNotNull(reader.nullableSetting())
                        }
                        reader.endObject()
                        config.copy(routes = routes)
                    }
                    else -> error("Unknown saved setting")
                }
            }
            reader.endObject()
            require(seen - setOf("semantic_model", "routing_automatic_fallback", "routing_fallback_model",
                "routing_fallback_on_language_change", "correction_cue", "spoken_line_breaks", "writing_tools") ==
                setOf("version", "active_model", "language", "enabled", "live_preview",
                "semantic_editing", "routing_enabled", "detector_model", "routes"))
            require(reader.peek() == JsonToken.END_DOCUMENT)
            config.also(::validateMetadata)
        }
    }

    fun save(context: Context, config: SpeakConfig) = synchronized(ModelRepository.mutationLock) {
        write(context, config, loadForSave(context))
    }

    internal fun suggestedModelLanguage(model: ModelSpec, current: String?): String? {
        if (!model.manualLanguage) return null
        return current?.takeIf { it in model.languages }
            ?: if (model.autoLanguage) null else model.languages.singleOrNull()
    }

    private fun SpeakConfig.withSpeechModel(
        model: ModelSpec,
        language: String?,
        routingEnabled: Boolean = this.routingEnabled,
    ): SpeakConfig = copy(
        activeModelId = model.id,
        language = language,
        enabled = enabled || activeModelId == null,
        routingEnabled = routingEnabled,
    )

    internal fun selectCatalogModel(context: Context, model: ModelSpec, language: String? = null): SpeakConfig =
        editStoredConfig(context, repairInvalid = true) { saved ->
            when (model.role) {
                ModelRole.ASR -> {
                    val cloud = CloudSettings(context).metadata(CloudTask.TRANSCRIPTION)
                    if (cloud.unreadable) throw DictationSettingsChangedException()
                    val selected = saved.withSpeechModel(model, language ?: suggestedModelLanguage(model, saved.language))
                    if (cloud.active) selected.copy(enabled = saved.enabled) else selected
                }
                ModelRole.LANGUAGE_DETECTOR -> saved.copy(detectorModelId = model.id)
                ModelRole.SEMANTIC -> saved.copy(semanticEnabled = true, semanticModelId = model.id)
                ModelRole.FORMATTER -> error("The formatter is enabled by installation")
            }
        }

    internal fun selectFirstModel(
        context: Context, displayed: SpeakConfig, model: ModelSpec, language: String,
    ): SpeakConfig = editStoredConfig(context, repairInvalid = true) { saved ->
        require(model.role == ModelRole.ASR && language in model.languages)
        val cloud = CloudSettings(context)
        if (saved != displayed || saved.activeModelId != null || cloud.active(CloudTask.TRANSCRIPTION) != null ||
            CloudTask.entries.any { cloud.metadata(it).unreadable }) {
            throw DictationSettingsChangedException()
        }
        saved.withSpeechModel(model, language.takeIf { model.manualLanguage })
    }

    internal fun useCatalogModelDirectly(
        context: Context, displayed: SpeakConfig, model: ModelSpec, language: String?,
    ): SpeakConfig = editStoredConfig(context) { saved ->
        require(model.role == ModelRole.ASR)
        if (saved != displayed || !saved.routingEnabled || CloudSettings(context).active(CloudTask.TRANSCRIPTION) != null ||
            !ModelRepository(context).isInstalled(model)) {
            throw DictationSettingsChangedException()
        }
        saved.withDirectSpeechModel(model, language ?: suggestedModelLanguage(model, saved.language))
    }

    private fun SpeakConfig.withDirectSpeechModel(model: ModelSpec, language: String?): SpeakConfig {
        // Pin an implicit fallback before changing which model is the default.
        val switchingDefault = routingEnabled && usesDefaultRoutingFallback && activeModelId != model.id
        val previousFallback = automaticFallbackModel(this)
        val fallback = if (switchingDefault) previousFallback?.id else routingFallbackModelId
        // A previously unusable implicit fallback must not become active just from switching modes.
        val newImplicitFallback = switchingDefault && previousFallback == null && model.autoLanguage
        return withSpeechModel(model, language, routingEnabled = false)
            .copy(routingFallbackModelId = fallback,
                routingAutomaticFallback = routingAutomaticFallback && !newImplicitFallback,
                routingFallbackOnLanguageChange = routingFallbackOnLanguageChange && !newImplicitFallback)
    }

    internal fun editRoutes(
        context: Context,
        additions: Map<String, String> = emptyMap(),
        removeLanguage: String? = null,
    ): SpeakConfig = synchronized(ModelRepository.mutationLock) {
        val saved = load(context)
        check(!saved.routingEnabled) { "Disable routing before editing routes" }
        val routes = saved.routes.toMutableMap()
        if (removeLanguage != null) routes.remove(removeLanguage)
        routes.putAll(additions)
        val next = saved.copy(routes = routes)
        write(context, next, saved)
        next
    }

    private fun czechEnglishDetector(config: SpeakConfig, isInstalled: (ModelSpec) -> Boolean): ModelSpec? {
        val languages = config.routes.keys + preferredBilingualModels.keys
        val compatible = ModelCatalog.detectors.filter { it.languages.containsAll(languages) && isInstalled(it) }
        return compatible.firstOrNull { it.id == config.detectorModelId }
            ?: compatible.firstOrNull { it.id == ModelCatalog.VOXLINGUA_MODEL_ID }
            ?: compatible.firstOrNull { it.id == "whisper-base-lid" }
            ?: compatible.firstOrNull()
    }

    internal fun czechEnglishPreset(config: SpeakConfig, isInstalled: (ModelSpec) -> Boolean): CzechEnglishPreset? {
        if (config.routingEnabled) return null
        val detector = czechEnglishDetector(config, isInstalled) ?: return null
        fun speechModel(language: String): ModelSpec? {
            config.routes[language]?.let { return ModelCatalog.byId(it)?.takeIf(isInstalled) }
            if (language == "cs" && config.activeModelId == ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID) {
                ModelCatalog.byId(config.activeModelId)?.takeIf(isInstalled)?.let { return it }
            }
            return preferredBilingualModels.getValue(language).firstNotNullOfOrNull { id ->
                ModelCatalog.byId(id)?.takeIf(isInstalled)
            } ?: ModelCatalog.asrModels.firstOrNull { language in it.languages && isInstalled(it) }
        }
        val preset = CzechEnglishPreset(speechModel("cs") ?: return null, speechModel("en") ?: return null, detector)
        return preset.takeIf {
            config.detectorModelId != detector.id || it.routes.any { (language, modelId) -> config.routes[language] != modelId }
        }
    }

    internal fun applyCzechEnglishPreset(context: Context, displayed: CzechEnglishPreset): SpeakConfig =
        editStoredConfig(context) { saved ->
            val repository = ModelRepository(context)
            if (czechEnglishPreset(saved, repository::isInstalled) != displayed) throw DictationSettingsChangedException()
            saved.copy(routes = saved.routes + displayed.routes, detectorModelId = displayed.detector.id)
        }

    internal fun useOrukeetForCzechAndEnglish(context: Context, displayed: SpeakConfig): SpeakConfig =
        editStoredConfig(context) { saved ->
            val model = checkNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
            val cloud = CloudSettings(context).metadata(CloudTask.TRANSCRIPTION)
            if (cloud.active || cloud.unreadable ||
                saved.activeModelId != displayed.activeModelId || saved.language != displayed.language ||
                saved.routingEnabled != displayed.routingEnabled || !ModelRepository(context).isInstalled(model)) {
                throw DictationSettingsChangedException()
            }
            saved.withDirectSpeechModel(model, language = null)
        }

    internal fun setDictationEnabled(context: Context, enabled: Boolean): SpeakConfig =
        editStoredConfig(context) { it.copy(enabled = enabled) }

    internal fun setLivePreview(context: Context, enabled: Boolean): SpeakConfig =
        editStoredConfig(context) { it.copy(livePreview = enabled) }

    internal fun setWritingTools(context: Context, enabled: Boolean): SpeakConfig =
        editStoredConfig(context) { it.copy(writingTools = enabled) }

    internal fun setTextCleanupEnabled(context: Context, enabled: Boolean): SpeakConfig =
        editStoredConfig(context) { it.copy(semanticEnabled = enabled) }

    internal fun setCorrectionCue(context: Context, cue: String): SpeakConfig =
        editStoredConfig(context) { it.copy(correctionCue = cue.trim().ifEmpty { null }) }

    internal fun setSpokenLineBreaks(context: Context, enabled: Boolean): SpeakConfig =
        editStoredConfig(context) { it.copy(spokenLineBreaks = enabled) }

    internal fun setDictationLanguage(context: Context, displayedModelId: String, language: String?): SpeakConfig =
        editStoredConfig(context) { saved ->
            if (saved.routingEnabled || saved.activeModelId != displayedModelId) throw DictationSettingsChangedException()
            saved.copy(language = language)
        }

    internal fun setRoutingEnabled(context: Context, enabled: Boolean): SpeakConfig =
        editStoredConfig(context) { saved ->
            val active = ModelCatalog.byId(saved.activeModelId)
            val updated = saved.copy(routingEnabled = enabled)
            val dictationEnabled = saved.enabled && (CloudSettings(context).active(CloudTask.TRANSCRIPTION) != null ||
                active != null && (!updated.requiresDefaultModelFiles || ModelRepository(context).isInstalled(active)))
            updated.copy(enabled = dictationEnabled)
        }

    internal fun setRoutingFallbackEnabled(context: Context, enabled: Boolean): SpeakConfig =
        editStoredConfig(context) { it.copy(routingAutomaticFallback = enabled) }

    internal fun setRoutingFallbackOnLanguageChange(context: Context, enabled: Boolean): SpeakConfig =
        editStoredConfig(context) { it.copy(routingFallbackOnLanguageChange = enabled) }

    internal fun setRoutingFallbackModel(context: Context, modelId: String?): SpeakConfig =
        editStoredConfig(context) { it.copy(routingFallbackModelId = modelId) }

    internal fun stopUsingModel(context: Context, modelId: String): SpeakConfig = editStoredConfig(context) { saved ->
        val active = saved.activeModelId == modelId
        val fallback = saved.routingFallbackModelId == modelId
        val routing = saved.routingEnabled && !active && saved.detectorModelId != modelId && modelId !in saved.routes.values
        saved.copy(
            activeModelId = saved.activeModelId.takeUnless { active },
            language = saved.language.takeUnless { active },
            enabled = saved.enabled && (CloudSettings(context).active(CloudTask.TRANSCRIPTION) != null ||
                !active && (routing && !saved.usesDefaultRoutingFallback ||
                    ModelCatalog.byId(saved.activeModelId)?.let { ModelRepository(context).isInstalled(it) } == true)),
            routingEnabled = routing,
            detectorModelId = saved.detectorModelId.takeUnless { it == modelId },
            routes = saved.routes.filterValues { it != modelId },
            semanticEnabled = saved.semanticEnabled && saved.semanticModelId != modelId,
            writingTools = saved.writingTools && saved.semanticModelId != modelId,
            routingAutomaticFallback = saved.routingAutomaticFallback && !fallback,
            routingFallbackOnLanguageChange = saved.routingFallbackOnLanguageChange && !fallback,
            routingFallbackModelId = saved.routingFallbackModelId.takeUnless { fallback },
        )
    }

    private fun loadForSave(context: Context): SpeakConfig = try {
        load(context)
    } catch (_: Exception) {
        // Invalid saved settings cannot exempt any models from installation checks.
        SpeakConfig()
    }

    private fun editStoredConfig(
        context: Context,
        repairInvalid: Boolean = false,
        change: (SpeakConfig) -> SpeakConfig,
    ): SpeakConfig =
        synchronized(ModelRepository.mutationLock) {
            val saved = if (repairInvalid) loadForSave(context) else load(context)
            val next = change(saved)
            write(context, next, saved)
            next
        }

    private fun write(context: Context, config: SpeakConfig, saved: SpeakConfig) {
        validate(context, config, saved)
        val json = JSONObject()
            .put("version", 1)
            .put("active_model", config.activeModelId ?: JSONObject.NULL)
            .put("language", config.language ?: JSONObject.NULL)
            .put("enabled", config.enabled)
            .put("live_preview", config.livePreview)
            .put("semantic_editing", config.semanticEnabled)
            .put("semantic_model", config.semanticModelId)
            .put("routing_enabled", config.routingEnabled)
            .put("detector_model", config.detectorModelId ?: JSONObject.NULL)
            .put("routes", JSONObject(config.routes))
        if (config.routingAutomaticFallback) json.put("routing_automatic_fallback", true)
        if (config.routingFallbackOnLanguageChange) json.put("routing_fallback_on_language_change", true)
        config.routingFallbackModelId?.let { json.put("routing_fallback_model", it) }
        config.correctionCue?.let { json.put("correction_cue", it) }
        if (config.spokenLineBreaks) json.put("spoken_line_breaks", true)
        if (config.writingTools) json.put("writing_tools", true)
        check(context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit().putString(CONFIGURATION_KEY, json.toString()).commit()) {
            "Dictation settings could not be saved. Try again."
        }
    }

    private fun validate(context: Context, config: SpeakConfig, saved: SpeakConfig) {
        validateMetadata(config)
        // Turning off only this fallback must work even after an assigned model becomes unavailable.
        if (saved.routingFallbackOnLanguageChange && config == saved.copy(routingFallbackOnLanguageChange = false)) return
        val repository = ModelRepository(context)
        val localRecognition = config.enabled && CloudSettings(context).active(CloudTask.TRANSCRIPTION) == null
        val checkRoutingAvailability = config.routingEnabled && (localRecognition || !saved.routingEnabled)
        val active = ModelCatalog.byId(config.activeModelId)
        require(!localRecognition || active != null) { "Select a model before starting dictation" }
        val checkDefaultAvailability = config.requiresDefaultModelFiles && (localRecognition || checkRoutingAvailability)
        if (active != null && (checkDefaultAvailability || active.id != saved.activeModelId)) {
            check(repository.isInstalled(active)) { "Install the selected model first" }
        }
        if (config.routingEnabled) {
            val detector = requireNotNull(ModelCatalog.byId(config.detectorModelId)) { "Select a language detector" }
            if (checkRoutingAvailability || detector.id != saved.detectorModelId) {
                check(repository.isInstalled(detector)) { "Install the language detector first" }
            }
            check(config.routes.isNotEmpty()) { "Add at least one installed language route" }
            require(config.routes.keys.all { it in detector.languages }) {
                "The selected detector does not identify every configured route language"
            }
        }
        config.routes.filter { (language, id) -> checkRoutingAvailability || saved.routes[language] != id }
            .values.toSet().forEach { id ->
                check(repository.isInstalled(requireNotNull(ModelCatalog.byId(id)))) { "Install every configured language model first" }
            }
        val fallbackId = config.routingFallbackModelId
        val fallbackChanged = (fallbackId ?: config.activeModelId) != (saved.routingFallbackModelId ?: saved.activeModelId)
        val preservingFallback = saved.routingEnabled && !config.routingEnabled && saved.usesDefaultRoutingFallback &&
            !fallbackChanged
        if (fallbackId != null && fallbackId != saved.routingFallbackModelId && !preservingFallback ||
            (config.routingEnabled || fallbackId != null) && config.routingAutomaticFallback &&
            (fallbackChanged || !saved.routingAutomaticFallback)) {
            check(automaticFallbackModel(config)?.let(repository::isInstalled) == true) {
                "Install the selected fallback model first"
            }
        }
        if (config.routingFallbackOnLanguageChange &&
            (!saved.routingFallbackOnLanguageChange || config.routingEnabled && fallbackChanged)) {
            val fallback = automaticFallbackModel(config)
            check(config.routingEnabled && fallback != null && repository.isInstalled(fallback) &&
                supportsLanguageChangeFallback(config, fallback, repository::isInstalled)) {
                "Choose a fallback model with two installed routes and an installed streaming route"
            }
        }
        val checkCleanupAvailability = (config.enabled && !saved.enabled && CloudSettings(context).active(CloudTask.CLEANUP) == null) || !saved.semanticEnabled ||
            config.semanticModelId != saved.semanticModelId
        if (config.semanticEnabled && checkCleanupAvailability) check(repository.isInstalled(semanticModel(config))) {
            "Install the local editing model first"
        }
    }

    fun semanticModel(config: SpeakConfig): ModelSpec = requireNotNull(ModelCatalog.byId(config.semanticModelId)) {
        "Unknown text cleanup model"
    }.also { require(it.role == ModelRole.SEMANTIC) { "Choose a text cleanup model" } }

    internal fun automaticFallbackModel(config: SpeakConfig): ModelSpec? =
        ModelCatalog.byId(config.routingFallbackModelId ?: config.activeModelId)
            ?.takeIf { it.role == ModelRole.ASR && it.autoLanguage }

    internal fun supportsLanguageChangeFallback(
        config: SpeakConfig, model: ModelSpec, isInstalled: (ModelSpec) -> Boolean,
    ): Boolean = config.hasStreamingRoute(isInstalled) && config.routes.count { (language, id) ->
        language in model.languages && ModelCatalog.byId(id)?.let(isInstalled) == true
    } >= 2

    fun selectModel(config: SpeakConfig, detectedLanguage: String?, installedIds: Set<String>): ModelSpec =
        selectRecognition(config, detectedLanguage, installedIds).model

    internal fun selectRecognition(
        config: SpeakConfig,
        detectedLanguage: String?,
        installedIds: Set<String>,
        allowAutomaticFallback: Boolean = true,
    ): RecognitionChoice = selectRecognition(config, detectedLanguage, allowAutomaticFallback) { it.id in installedIds }

    internal fun selectRecognition(
        config: SpeakConfig,
        detectedLanguage: String?,
        allowAutomaticFallback: Boolean = true,
        previewLanguage: String? = null,
        isInstalled: (ModelSpec) -> Boolean,
    ): RecognitionChoice {
        validateMetadata(config)
        val active = requireNotNull(ModelCatalog.byId(config.activeModelId)) { "Select a dictation model" }
        if (config.routingEnabled) {
            val routedId = detectedLanguage?.let(config.routes::get)
            if (routedId != null) {
                val routed = requireNotNull(ModelCatalog.byId(routedId))
                if (isInstalled(routed)) {
                    if (allowAutomaticFallback && config.routingFallbackOnLanguageChange &&
                        previewLanguage != null && previewLanguage != detectedLanguage && previewLanguage in config.routes) {
                        val fallback = automaticFallbackModel(config)
                        val previewModel = ModelCatalog.byId(config.routes[previewLanguage])
                        if (fallback != null && previewLanguage in fallback.languages && detectedLanguage in fallback.languages &&
                            previewModel != null && isInstalled(previewModel) && isInstalled(fallback) &&
                            config.hasStreamingRoute(isInstalled)) {
                            return RecognitionChoice(fallback, null)
                        }
                    }
                    return RecognitionChoice(routed, detectedLanguage)
                }
            }
            val fallback = if (routedId == null && allowAutomaticFallback && config.routingAutomaticFallback) {
                automaticFallbackModel(config)
            } else null
            if (fallback != null && isInstalled(fallback)) return RecognitionChoice(fallback, null)
            val detectorLanguages = ModelCatalog.byId(config.detectorModelId)?.languages.orEmpty()
            throw MissingLanguageRouteException(detectedLanguage?.takeIf { it in detectorLanguages }, routedId, fallback?.id)
        }
        // A failed preview verification may have invalidated the model before final decoding.
        if (!isInstalled(active)) throw ModelIntegrityException()
        return RecognitionChoice(active, config.language)
    }

    private fun validateMetadata(config: SpeakConfig) {
        semanticModel(config)
        require(config.correctionCue?.let(SpokenCorrectionCue::isValid) != false) { "Invalid spoken correction cue" }
        require(config.routingFallbackModelId == null || automaticFallbackModel(config) != null) {
            "Choose a fallback speech model that supports automatic language selection"
        }
        val active = config.activeModelId?.let { id ->
            requireNotNull(ModelCatalog.byId(id)) { "Unknown dictation model" }.also {
                require(it.role == ModelRole.ASR) { "Choose a speech recognition model" }
            }
        }
        require(config.language == null || config.language in ModelCatalog.languages) { "Unsupported dictation language" }
        if (active != null && !config.routingEnabled) {
            require(config.language == null || active.manualLanguage) { "This model chooses its language automatically" }
            require(config.language != null || active.autoLanguage) { "Choose a language for this model" }
            require(config.language == null || config.language in active.languages) { "This model does not support the selected language" }
        }
        config.detectorModelId?.let { id ->
            val detector = requireNotNull(ModelCatalog.byId(id)) { "Unknown language detector" }
            require(detector.languageIdentification) { "This model cannot identify languages" }
        }
        require(config.routes.size <= ModelCatalog.languages.size) { "Too many language routes" }
        config.routes.forEach { (language, modelId) ->
            val model = requireNotNull(ModelCatalog.byId(modelId)) { "Unknown language route model" }
            require(language in ModelCatalog.languages && model.role == ModelRole.ASR && language in model.languages) {
                "The route model does not support this language"
            }
        }
        require(!config.routingEnabled || config.detectorModelId != null && active != null) {
            "Select a default model and language detector before enabling routing"
        }
    }

    private fun JsonReader.nullableSetting(): String? {
        if (peek() == JsonToken.NULL) { nextNull(); return null }
        require(peek() == JsonToken.STRING)
        return nextString().also { require(it.length <= 80) }
    }

    private fun JsonReader.booleanSetting(): Boolean {
        require(peek() == JsonToken.BOOLEAN)
        return nextBoolean()
    }
}
