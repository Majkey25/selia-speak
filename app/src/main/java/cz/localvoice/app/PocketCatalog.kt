package cz.localvoice.app

import android.util.Half
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

/** Only the publisher's step graph and built-in voices. No recorder, encoder or remote synthesis. */
internal object PocketCatalog {
    private fun pack(
        tag: String, publisher: String, revision: String, directory: String, speakers: List<String>,
        graphBytes: Long, graphHash: String, metadataBytes: Long, metadataHash: String,
    ): LocalVoiceSpec {
        val repo = "https://huggingface.co/$publisher"
        val url = "$repo/resolve/$revision$directory"
        val files = listOf(
            LocalVoiceFile("model.onnx", "$url/model.onnx", graphBytes, graphHash),
            LocalVoiceFile("assets.json", "$url/assets.json", metadataBytes, metadataHash),
        )
        return LocalVoiceSpec(
            LocalVoicePack(
                id = "tts-pocket-$tag-${revision.take(8)}",
                name = "Pocket TTS · ${tag.uppercase()}",
                languages = listOf(tag),
                bytes = files.sumOf { it.size },
                license = "CC BY 4.0",
                licenseUrl = "https://creativecommons.org/licenses/by/4.0/",
                source = "$repo/tree/$revision$directory",
                speakers = speakers,
            ),
            LocalVoiceEngineKind.POCKET, files, mapOf(tag to tag),
        )
    }

    val specs = listOf(
        pack(
            "cs", "Failing9617/pocket-tts-czech-onnx", "9342a9e1d5a3318ccfbdb5989089d52fabcb30b8", "",
            listOf("Ženíšek"),
            173_600_683, "84438072dc2f326c06f4490d936a83a340930e3208f83036e567ab3ead0ab3f4",
            512_813, "87505b40c5cd2df3c1d64c714df95f836bec6c68e60ade77695d30e9ae3f22ec",
        ),
        pack(
            "en", "thewh1teagle/pocket-tts-onnx", "110f5251188e9407b4f724acdd8b0dfd0b20692a", "/en",
            listOf("Alba", "Anna", "Liat", "Michael", "Omer"),
            176_992_315, "010c6701d007277e6b37440b909de098200802fddbe70f74e890763b5dd43745",
            1_654_421, "82db670c52c35d0dd9440339af0a02269b8e19f9531c97673b0f2244d37a9b23",
        ),
    )

    fun forLanguage(tag: String) = specs.singleOrNull { tag in it.pack.languages }?.pack

    fun contains(pack: LocalVoicePack) = specs.any { it.pack == pack }

    /** Keep the verified directory leased through the last native frame. */
    suspend fun <T> withVoice(
        store: LocalVoiceStore, pack: LocalVoicePack, speaker: Int, profile: FloatArray? = null,
        play: suspend (PocketVoice) -> T,
    ): T {
        require(contains(pack) && speaker in pack.speakers.indices)
        val tag = pack.languages.single()
        val caller = coroutineContext
        return store.acquireVerified(pack) { caller.ensureActive() }.use {
            caller.ensureActive()
            val root = store.directory(pack)
            val metadata = JSONObject(root.resolve("assets.json").readText())
            val tokenizer = Base64.getDecoder().decode(metadata.getString("tokenizer"))
            val voice = profile ?: run {
                val key = if (tag == "cs") "cs_m_zenisek" else pack.speakers[speaker].lowercase()
                val encoded = metadata.getJSONObject("voices").getString(key)
                decodeSpeaker(Base64.getDecoder().decode(encoded))
            }
            caller.ensureActive()
            PocketVoice(mapOf(tag to tokenizer), { root.resolve("model.onnx") }, { voice }).use { play(it) }
        }
    }

    // The pinned JSON stores each 1024-value conditioning frame as little-endian binary16.
    // Lint 31.13 follows the annotated Short through Half.toFloat itself and reports
    // the converted Float as an implicit widening. The bit-pattern test checks this conversion.
    @android.annotation.SuppressLint("HalfFloat")
    internal fun decodeSpeaker(data: ByteArray): FloatArray {
        require(data.size in 2048..252 * 2048 && data.size % 2048 == 0)
        val buffer = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        val values = FloatArray(data.size / 2)
        for (i in values.indices) values[i] = Half.toFloat(buffer.short)
        require(values.all { it in -100f..100f } && values.any { it != 0f })
        return values
    }
}
