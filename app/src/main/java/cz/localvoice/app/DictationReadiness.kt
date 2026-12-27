package cz.localvoice.app

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes

internal enum class DictationStep(
    @param:StringRes val title: Int,
    @param:StringRes val detail: Int,
    @param:StringRes val action: Int,
    @param:DrawableRes val icon: Int,
) {
    CLOUD(R.string.status_cloud_unreadable, R.string.cloud_unreadable, R.string.cloud_settings, R.drawable.ic_cloud),
    MODEL(R.string.status_choose_model, R.string.status_choose_model_detail, R.string.choose_model, R.drawable.ic_models),
    MICROPHONE(R.string.status_microphone, R.string.status_microphone_detail, R.string.allow_microphone, R.drawable.ic_mic),
    ACCESS(R.string.status_accessibility, R.string.status_accessibility_detail, R.string.review_accessibility, R.drawable.ic_shield),
    DISCONNECTED(R.string.status_service_disconnected, R.string.status_service_disconnected_detail,
        R.string.review_accessibility, R.drawable.ic_shield),
    DETECTOR(R.string.status_detector_missing, R.string.status_model_restore_detail, R.string.choose_detector, R.drawable.ic_language),
    ROUTE(R.string.status_route_model_missing, R.string.status_route_model_restore_detail, R.string.choose_model, R.drawable.ic_models),
    CLEANUP(R.string.status_cleanup_missing, R.string.status_model_restore_detail, R.string.install_semantic, R.drawable.ic_edit),
    PAUSED(R.string.status_paused, R.string.status_paused_detail, R.string.resume_dictation, R.drawable.ic_play),
    READY(R.string.status_ready, R.string.status_ready_detail, R.string.try_dictation, R.drawable.ic_mic),
}

internal data class DictationReadiness(
    val step: DictationStep,
    val speechReady: Boolean,
    val microphoneGranted: Boolean,
    val floatingReady: Boolean,
    val missingRouteId: String?,
) {
    val completed get() = listOf(speechReady, microphoneGranted, floatingReady).count { it }
}

// Keep the dashboard and the practice field on the same recovery path. Android can list the
// service as enabled before it binds, and either cloud task can replace its local counterpart.
internal fun dictationReadiness(
    config: SpeakConfig,
    installed: Set<String>,
    cloud: Map<CloudTask, CloudSettings.Metadata>,
    microphoneGranted: Boolean,
    accessGranted: Boolean,
    connected: Boolean,
): DictationReadiness {
    val local = cloud[CloudTask.TRANSCRIPTION]?.active != true
    val routing = local && config.routingEnabled
    // An enabled route can still work without its default. Resuming must validate a required fallback.
    val hasDefault = config.activeModelId != null && (config.activeModelId in installed ||
        routing && (config.enabled || !config.requiresDefaultModelFiles))
    val missingDetector = routing && config.detectorModelId !in installed
    val missingRoute = if (routing) config.routes.values.firstOrNull { it !in installed } else null
    val missingCleanup = cloud[CloudTask.CLEANUP]?.active != true && config.semanticEnabled && config.semanticModelId !in installed
    val step = when {
        cloud.values.any { it.unreadable } -> DictationStep.CLOUD
        local && !hasDefault -> DictationStep.MODEL
        !microphoneGranted -> DictationStep.MICROPHONE
        !accessGranted -> DictationStep.ACCESS
        !connected -> DictationStep.DISCONNECTED
        missingDetector -> DictationStep.DETECTOR
        missingRoute != null -> DictationStep.ROUTE
        missingCleanup -> DictationStep.CLEANUP
        !config.enabled -> DictationStep.PAUSED
        else -> DictationStep.READY
    }
    return DictationReadiness(
        step, !local || hasDefault && !missingDetector && missingRoute == null,
        microphoneGranted, accessGranted && connected, missingRoute,
    )
}

// Prefer an installed model. With no matching download, offer the smallest compatible file
// and leave accuracy comparisons to the full catalog. Never assume an unsupported language.
internal fun starterModel(language: String, installed: Set<String>, totalRamBytes: Long): ModelSpec? {
    val compatible = compatibleStarters(language, totalRamBytes)
    val available = compatible.filter { it.id in installed }
    return recommendedSpeechModel(available, language)?.let(ModelCatalog::byId)
        ?: available.ifEmpty { compatible }.minByOrNull(ModelSpec::totalBytes)
}

private fun compatibleStarters(language: String, totalRamBytes: Long) = ModelCatalog.asrModels.filter {
    language in it.languages && (it.minRamBytes == null || it.minRamBytes <= totalRamBytes)
}

internal fun measuredStarter(language: String, totalRamBytes: Long): ModelSpec? {
    val compatible = compatibleStarters(language, totalRamBytes)
    return recommendedSpeechModel(compatible, language)?.let(ModelCatalog::byId)
        ?: compatible.singleOrNull { model -> model.benchmarks.any { it.language == language } }
}
