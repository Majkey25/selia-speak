package cz.localvoice.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.net.URI
import java.security.KeyStore
import java.util.UUID
import java.util.concurrent.CopyOnWriteArraySet
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONObject

internal enum class CloudTask { TRANSCRIPTION, CLEANUP }

internal data class CloudProfile(
    val providerId: String,
    val baseUrl: String,
    val model: String,
    val enabled: Boolean,
    val revision: String = "",
    val askBeforeSending: Boolean = true,
    val shareLanguage: Boolean = false,
    val targetLanguage: String? = null,
)

internal data class CloudProvider(
    val id: String,
    val label: String,
    val baseUrl: String,
    val supportsTranscription: Boolean,
    val supportsCleanup: Boolean,
    val liveModel: GeminiLiveModel? = null,
)

internal enum class GeminiLiveModel(val id: String, val label: String, val publishedFreeTokensPerMinute: Int) {
    TRANSCRIPTION("gemini-4-live", "Gemini 4 Live", 65_000),
    TRANSLATION("gemini-4-live-translate", "Gemini 4 Live Translate", 20_000);

    companion object {
        const val BASE_URL = "https://generativelanguage.googleapis.com"

        // https://aistudio.google.com/docs/live-api/live-translate#supported-languages
        val targetLanguages = setOf(
            "af", "ak", "sq", "am", "ar", "hy", "az", "eu", "be", "bn", "bg", "my", "ca", "zh-Hans",
            "zh-Hant", "hr", "cs", "da", "nl", "en", "et", "fil", "fi", "fr", "gl", "ka", "de", "el",
            "gu", "ha", "he", "hi", "hu", "is", "id", "it", "ja", "jv", "kn", "kk", "km", "rw", "ko",
            "lo", "lv", "lt", "mk", "ms", "ml", "mr", "mn", "ne", "no", "nb", "fa", "pl", "pt-BR",
            "pt-PT", "pa", "ro", "ru", "sr", "sd", "si", "sk", "sl", "es", "su", "sw", "sv", "ta",
            "te", "th", "tr", "uk", "ur", "uz", "vi", "zu",
        )
    }
}

internal val CloudProfile.liveModel: GeminiLiveModel?
    get() = GeminiLiveModel.entries.firstOrNull { it.id == providerId }

internal val cloudProviders = listOf(
    CloudProvider("openai", "OpenAI", "https://api.openai.com/v1", true, true),
    CloudProvider("groq", "Groq", "https://api.groq.com/openai/v1", true, true),
    CloudProvider("mistral", "Mistral", "https://api.mistral.ai/v1", true, true),
    CloudProvider("gemini", "Google Gemini", "https://generativelanguage.googleapis.com/v1beta/openai", false, true),
    *GeminiLiveModel.entries.map {
        CloudProvider(it.id, it.label, GeminiLiveModel.BASE_URL, true, false, it)
    }.toTypedArray(),
    CloudProvider("deepseek", "DeepSeek", "https://api.deepseek.com", false, true),
    CloudProvider("openrouter", "OpenRouter", "https://openrouter.ai/api/v1", false, true),
    CloudProvider("together", "Together AI", "https://api.together.ai/v1", false, true),
    CloudProvider("fireworks", "Fireworks AI", "https://api.fireworks.ai/inference/v1", false, true),
    CloudProvider("xai", "xAI", "https://api.x.ai/v1", false, true),
    CloudProvider("deepinfra", "DeepInfra", "https://api.deepinfra.com/v1/openai", false, true),
    CloudProvider("nvidia", "NVIDIA", "https://integrate.api.nvidia.com/v1", false, true),
    CloudProvider("cerebras", "Cerebras", "https://api.cerebras.ai/v1", false, true),
    CloudProvider("sambanova", "SambaNova", "https://api.sambanova.ai/v1", false, true),
    CloudProvider("custom", "Custom", "", true, true),
)

internal class CloudRequestException(val rateLimited: Boolean = false) : RuntimeException(
    if (rateLimited) "Cloud provider rate limit reached" else "Cloud request unavailable",
)

internal const val MAX_CLOUD_MODEL_LENGTH = 256
internal const val MAX_CLOUD_KEY_LENGTH = 8_192
private val endpointPath = Regex("[/A-Za-z0-9._~-]*")

internal fun validCloudModel(model: String) = model.length in 1..MAX_CLOUD_MODEL_LENGTH && model.all { it.code in 33..126 }

internal fun validCloudKey(key: String) = key.length in 1..MAX_CLOUD_KEY_LENGTH && key.all { it.code in 33..126 }

internal fun validCloudEndpoint(baseUrl: String): Boolean {
    if (baseUrl.length !in 1..2048) return false
    val uri = try { URI(baseUrl) } catch (_: java.net.URISyntaxException) { return false }
    return uri.scheme == "https" && !uri.host.isNullOrEmpty() && uri.rawUserInfo == null &&
        uri.rawQuery == null && uri.rawFragment == null && uri.port in -1..65535 && uri.port != 0 &&
        uri.rawPath.matches(endpointPath) && uri.rawPath.split('/').none { it == "." || it == ".." }
}

internal fun CloudProfile.validated(task: CloudTask): CloudProfile {
    val provider = requireNotNull(cloudProviders.find { it.id == providerId })
    require(if (task == CloudTask.TRANSCRIPTION) provider.supportsTranscription else provider.supportsCleanup)
    require(task == CloudTask.CLEANUP || !shareLanguage)
    require(provider.liveModel == null || model == provider.liveModel.id)
    require(if (provider.liveModel == GeminiLiveModel.TRANSLATION) targetLanguage in GeminiLiveModel.targetLanguages
        else targetLanguage == null)
    require(validCloudModel(model))
    require(validCloudEndpoint(baseUrl))
    val endpoint = baseUrl.trimEnd('/')
    require(provider.id == "custom" || endpoint == provider.baseUrl)
    return copy(baseUrl = endpoint)
}

internal class CloudSettings(context: Context) {
    private val directory = context.applicationContext.noBackupFilesDir
    private class Entry(val profile: CloudProfile, val key: String)

    data class Metadata(val profile: CloudProfile?, val hasKey: Boolean, val unreadable: Boolean = false) {
        val active get() = profile?.enabled == true && hasKey
        val activeProfile get() = profile?.takeIf { active }
    }
    private val cache = mutableMapOf<CloudTask, Metadata>()
    private var observedGeneration = -1L

    fun metadata(task: CloudTask): Metadata = synchronized(lock) {
        if (observedGeneration != generation) {
            cache.clear()
            observedGeneration = generation
        }
        cache.getOrPut(task) {
            val entry = try {
                read(task)
            } catch (_: Exception) {
                // A temporary storage failure must not disable a task for the service lifetime.
                return@synchronized Metadata(null, hasKey = false, unreadable = true)
            }
            Metadata(entry?.profile, !entry?.key.isNullOrEmpty())
        }
    }

    fun profile(task: CloudTask): CloudProfile? = metadata(task).profile

    fun active(task: CloudTask): CloudProfile? = metadata(task).activeProfile

    fun hasKey(task: CloudTask): Boolean = metadata(task).hasKey

    fun authorizedKey(task: CloudTask, expected: CloudProfile, cancel: (() -> Unit)? = null): String = synchronized(lock) {
        val key = readAvailable(task)?.takeIf { it.profile == expected && expected.enabled && it.key.isNotEmpty() }?.key
            ?: throw CloudRequestException()
        if (cancel != null) activeRequests.getOrPut(task) { mutableSetOf() }.add(cancel)
        key
    }

    fun finishRequest(task: CloudTask, cancel: () -> Unit) {
        synchronized(lock) { activeRequests[task]?.remove(cancel) }
    }

    fun save(task: CloudTask, profile: CloudProfile, replacementKey: String?, expectedRevision: String? = null) {
        synchronized(lock) {
            val prior = try {
                read(task)
            } catch (_: Exception) {
                generation++
                throw CloudRequestException()
            }
            verifyRevision(prior, expectedRevision)
            write(task, profile, replacementKey, prior)
            activeRequests.remove(task)?.forEach { cancel -> cancel() }
        }
        listeners.forEach { it(task) }
    }

    private fun verifyRevision(entry: Entry?, expected: String?) {
        if (expected != null && expected != entry?.profile?.revision.orEmpty()) {
            generation++
            throw CloudRequestException()
        }
    }

    private fun write(task: CloudTask, profile: CloudProfile, replacementKey: String?, prior: Entry?) {
        val next = profile.validated(task).copy(revision = UUID.randomUUID().toString())
        val retained = if (replacementKey == null) prior?.takeIf {
            it.profile.providerId == next.providerId && it.profile.baseUrl == next.baseUrl
        }?.key else null
        val key = replacementKey ?: retained.orEmpty()
        require(validCloudKey(key) || key.isEmpty() && !next.enabled)
        try {
            val payload = JSONObject().put("provider", next.providerId).put("url", next.baseUrl)
                .put("model", next.model).put("enabled", next.enabled).put("revision", next.revision)
                .put("askBeforeSending", next.askBeforeSending).put("shareLanguage", next.shareLanguage)
                .put("targetLanguage", next.targetLanguage)
                .put("key", key).toString().toByteArray(Charsets.UTF_8)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, storageKey(true))
            cipher.updateAAD(task.name.toByteArray(Charsets.UTF_8))
            val ciphertext = cipher.doFinal(payload)
            check(cipher.iv.size == 12)
            val file = file(task)
            val output = file.startWrite()
            try {
                val data = DataOutputStream(output)
                data.write(cipher.iv)
                data.writeInt(ciphertext.size)
                data.write(ciphertext)
                file.finishWrite(output)
            } catch (error: Throwable) {
                file.failWrite(output)
                throw error
            }
            // Some Android versions only log failed syncs or renames.
            check(read(task)?.profile == next)
        } catch (_: Exception) {
            throw CloudRequestException()
        } finally {
            generation++
        }
    }

    fun remove(task: CloudTask, expectedRevision: String? = null) {
        synchronized(lock) {
            if (expectedRevision != null) verifyRevision(readAvailable(task), expectedRevision)
            generation++
            val file = file(task)
            file.delete()
            try {
                file.openRead().use { throw CloudRequestException() }
            } catch (_: FileNotFoundException) {
                if (file.baseFile.exists()) throw CloudRequestException()
            }
            activeRequests.remove(task)?.forEach { cancel -> cancel() }
        }
        listeners.forEach { it(task) }
    }

    private fun file(task: CloudTask) = AtomicFile(File(directory, "cloud-${task.name}.bin"))

    private fun readAvailable(task: CloudTask): Entry? = try { read(task) } catch (_: Exception) { null }

    private fun read(task: CloudTask): Entry? {
        val file = file(task)
        val input = try {
            file.openRead()
        } catch (error: FileNotFoundException) {
            if (file.baseFile.exists()) throw error
            return null
        }
        val data = DataInputStream(input).use {
            val iv = ByteArray(12).also(it::readFully)
            val size = it.readInt()
            require(size in 16..65536)
            val ciphertext = ByteArray(size).also(it::readFully)
            require(it.read() == -1)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, storageKey(false), GCMParameterSpec(128, iv))
            cipher.updateAAD(task.name.toByteArray(Charsets.UTF_8))
            JSONObject(String(cipher.doFinal(ciphertext), Charsets.UTF_8))
        }
        val profile = CloudProfile(data.getString("provider"), data.getString("url"), data.getString("model"),
            data.getBoolean("enabled"), data.getString("revision"),
            askBeforeSending = data.optBoolean("askBeforeSending", true),
            shareLanguage = data.optBoolean("shareLanguage", false),
            targetLanguage = data.optString("targetLanguage").takeIf(String::isNotEmpty)).validated(task)
        return Entry(profile, data.getString("key"))
    }

    private fun storageKey(create: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        check(create)
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build())
            generateKey()
        }
    }

    companion object {
        private val lock = Any()
        private const val alias = "selia-cloud-settings-v1"
        private var generation = 0L
        private val activeRequests = mutableMapOf<CloudTask, MutableSet<() -> Unit>>()
        private val listeners = CopyOnWriteArraySet<(CloudTask) -> Unit>()

        fun registerListener(listener: (CloudTask) -> Unit) { listeners.add(listener) }
        fun unregisterListener(listener: (CloudTask) -> Unit) { listeners.remove(listener) }
    }
}
