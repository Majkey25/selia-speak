package cz.localvoice.app

import java.io.Closeable
import java.io.File
import java.util.Locale
import java.util.Random
import java.util.concurrent.CancellationException
import kotlin.math.abs
import kotlin.math.sqrt

internal data class PocketPrompt(val tag: String, val ids: IntArray, val question: Boolean)

private object PocketNative {
    init { System.loadLibrary("selia_vox_lid") }
    external fun open(path: String, english: Boolean, speaker: FloatArray): Long
    external fun begin(handle: Long, tokens: IntArray)
    external fun frame(handle: Long, noise: FloatArray, samples: FloatArray, start: Int): Float
    external fun close(handle: Long)
}

private val abbreviations = "Bc|Dr|Ing|JUDr|Mgr|MUDr|Mr|Mrs|Ms|St|č|doc|např|nám|popř|prof|resp|str|sv|tel|tj|tzv|ul"
// A period inside a date, before a lowercase word or after a title does not end the sentence.
private val sentenceBreak = Regex("""(?<=[?!…])[\s\u00a0]+|""" +
    """(?<=\.)(?<!(?:^|[^\p{L}])(?:$abbreviations)\.)[\s\u00a0]+(?![\p{Ll}\d])|[\r\n]+""")

internal fun pocketSentences(text: String): List<String> = text.split(sentenceBreak)

/** The player serializes synthesis and joins any pending frame before closing this session. */
internal class PocketVoice(
    tokenizers: Map<String, ByteArray>,
    private val model: (String) -> File,
    private val speaker: (String) -> FloatArray,
) : Closeable {
    private val encoders = tokenizers.mapValues { (tag, bytes) -> PocketTokenizer(bytes, tag == "en") }
    private var handle = 0L
    private var active = ""
    private val checked = mutableMapOf<String, File>()

    fun prompts(text: String, preferred: String): Sequence<PocketPrompt> = sequence {
        require(preferred in encoders)
        var tag = preferred
        for (part in readerChunks(text, Locale.forLanguageTag(preferred), 140)) {
            for (raw in pocketSentences(part)) {
                val line = raw.replace('’', '\'').replace(Regex("[„“”«»\"]"), "").trim()
                if (line.none(Char::isLetterOrDigit)) continue
                if (encoders.size == 2) tag = language(line, tag)
                var phrase = pocketNumbers(line, tag)
                if (phrase.last().isLetterOrDigit()) phrase += "."
                val encoder = encoders.getValue(tag)
                while (phrase.isNotEmpty()) {
                    // Bound the text before BPE even if a long digit string expanded to many words.
                    var end = minOf(140, phrase.length)
                    var cut: String
                    var ids: IntArray
                    do {
                        if (end < phrase.length && phrase[end].isLowSurrogate()) end--
                        val space = if (end < phrase.length) phrase.lastIndexOf(' ', end) else -1
                        cut = phrase.take(if (space > end / 2) space else end).trimEnd()
                        ids = encoder.encode(cut)
                        if (ids.size <= 50) break
                        end = maxOf(2, cut.length * 49 / ids.size)
                    } while (true)
                    if (tag == "cs" && cut.first().isUpperCase()) {
                        val lower = encoder.encode(cut.replaceFirstChar { it.lowercase() })
                        if (lower.size <= 50 && (cut.substringBefore(' ') in softStarts ||
                                !cut.endsWith('?') && lower.size < ids.size)) ids = lower
                    }
                    yield(PocketPrompt(tag, ids, cut.endsWith('?')))
                    phrase = phrase.drop(cut.length).trimStart()
                }
            }
        }
    }

    private fun language(text: String, previous: String): String {
        val words = Regex("""\p{L}+(?:'\p{L}+)?""").findAll(text.lowercase()).map { it.value }.toList()
        if (words.isEmpty()) return previous
        val sample = words.joinToString(" ")
        var votes = encoders.getValue("cs").encode(sample).size - encoders.getValue("en").encode(sample).size
        for (word in words) {
            if (word in englishWords) votes += 2
            if (word in czechWords) votes -= 2
        }
        if (sample.any { it in "áčďéěíňóřšťúůýž" }) votes -= 2
        return when {
            votes > 0 -> "en"
            votes < 0 -> "cs"
            else -> previous
        }
    }

    fun generate(prompt: PocketPrompt): FloatArray {
        checkActive()
        val tag = prompt.tag
        require(tag in encoders && prompt.ids.size in 1..50)
        if (tag != active) {
            // Keep only one graph in native memory, including during a language change.
            close()
            // Both the download lease and the import lease keep verified files stable during playback.
            val graph = checked.getOrPut(tag) { model(tag) }
            val profile = speaker(tag)
            checkActive()
            handle = PocketNative.open(graph.absolutePath, tag == "en", profile)
            check(handle != 0L)
            active = tag
        }
        val seed = if (prompt.question) {
            if (tag == "cs") 71L else 39L
        } else if (prompt.ids.size <= 12) {
            if (tag == "cs") 39L else 37L
        } else if (tag == "cs") 42L else 71L
        val temperature = if (tag == "en") .53 else .51
        // Empty audio tells the player to go on with the next phrase.
        return render(prompt.ids, seed, temperature) ?: render(prompt.ids, seed + 101, temperature) ?: FloatArray(0)
    }

    private fun render(ids: IntArray, seed: Long, temperature: Double): FloatArray? {
        checkActive()
        PocketNative.begin(handle, ids)
        val limit = (12.5 * (ids.size / 3.0 + 3)).toInt()
        val samples = FloatArray((limit + 5) * FRAME)
        val noise = FloatArray(32)
        val random = Random(seed)
        var end = -1
        for (index in 0 until limit + 5) {
            checkActive()
            if (index >= limit && end < 0) return null
            for (i in noise.indices) noise[i] = (random.nextGaussian() * temperature).toFloat()
            val eos = PocketNative.frame(handle, noise, samples, index * FRAME)
            if (end < 0 && eos > -4f) end = index + 5
            if (index == end) return pocketAudio(samples, (index + 1) * FRAME)
        }
        return null
    }

    private fun checkActive() {
        if (Thread.currentThread().isInterrupted) throw CancellationException("Speech stopped")
    }

    override fun close() {
        if (handle != 0L) {
            PocketNative.close(handle)
            NativeMemory.returnFreed()
        }
        handle = 0
        active = ""
    }

    companion object {
        const val RATE = 24000
        private const val FRAME = 1920
        private val softStarts = setOf("Mám", "Někdy", "Když", "Všech", "Těsně", "První", "V", "Chceš", "Pak", "Vtom", "Kdo")
        private val czechWords = "je se v na pro ve jsem jsme jsou co jak ty mi kdy kde aby ale tak ano ze dobre dobrou rano ahoj diky".split(' ').toSet()
        private val englishWords = "the is are have you your we and what how can with would should this for of that it's hello yes no thanks".split(' ').toSet()
    }
}

// Use 10 ms RMS blocks to retain soft starts and remove the decoder's silent margins.
internal fun pocketAudio(samples: FloatArray, count: Int): FloatArray? {
    val hop = PocketVoice.RATE / 100
    val level = FloatArray(count / hop) { block ->
        var sum = 0.0
        for (i in block * hop until (block + 1) * hop) sum += samples[i] * samples[i]
        sqrt(sum / hop).toFloat()
    }
    if (level.any { !it.isFinite() }) return null
    val threshold = maxOf(.005f, level.max() * .035f)
    if (level.count { it > threshold } < 5) return null
    val first = level.indexOfFirst { it > threshold }
    if (first >= 300) return null
    val start = maxOf(0, first - 12) * hop
    val end = minOf(level.size, level.indexOfLast { it > threshold } + 15) * hop
    var peak = 0f
    var energy = 0.0
    for (i in start until end) {
        peak = maxOf(peak, abs(samples[i]))
        energy += samples[i] * samples[i]
    }
    val gain = minOf(.89f / peak, .096f / sqrt(energy / (end - start)).toFloat())
    return FloatArray(end - start) { i ->
        samples[start + i] * gain * minOf(120, i, end - start - i - 1) / 120
    }
}
