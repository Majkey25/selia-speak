package cz.localvoice.app

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal const val MODEL_TRIAL_SECONDS = 30

internal fun modelTrialComparison(primary: RecognitionChoice, model: ModelSpec): RecognitionChoice? {
    if (model.role != ModelRole.ASR || model.id == primary.model.id) return null
    val shared = model.languages.intersect(primary.model.languages)
    if (shared.isEmpty()) return null
    if (primary.language == null && model.autoLanguage) return RecognitionChoice(model, null)
    val language = primary.language ?: shared.singleOrNull() ?: return null
    if (language !in shared || !model.manualLanguage && !model.autoLanguage) return null
    return RecognitionChoice(model, language.takeIf { model.manualLanguage })
}

internal suspend fun prepareModelTrial(
    context: Context,
    captured: FloatArray,
): CapturedSpeech = withContext(Dispatchers.Default) {
    require(captured.size <= MODEL_TRIAL_SECONDS * AudioCapture.SAMPLE_RATE)
    val bounds = SpeechGate().findCapturedSpeechRange(captured)
        ?: recoverQuietSpeech(context, captured)
        ?: throw IllegalArgumentException("No speech detected")
    CapturedSpeech(captured, bounds)
}

internal suspend fun transcribeModelTrial(
    context: Context,
    choice: RecognitionChoice,
    speech: CapturedSpeech,
): RecognitionResult = withContext(Dispatchers.Default) {
    val repository = ModelRepository(context)
    // The reported time includes loading, so both models of a comparison start cold.
    SpeechEngineCache.shared.release()
    DictationModelFiles({ repository.acquireVerified(it, reuseRecent = false) }).use { files ->
        checkNotNull(DictationRecognition(context).recognizeBatch(choice, files::verify) { speech }.result)
    }
}
