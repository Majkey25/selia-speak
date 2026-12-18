package cz.localvoice.app

import android.content.Context
import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.zip.ZipInputStream
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal val LocalVoicePack.isImported: Boolean get() = id.startsWith("pocket-")

/** Import only data. Never load arbitrary graphs or deserialize Python objects. */
internal class PocketStore(private val root: File, private val downloads: LocalVoiceStore? = null) {
    constructor(context: Context) : this(File(context.noBackupFilesDir, "pocket-voices"), LocalVoices.store(context))

    private val idPattern = Regex("pocket-[a-f0-9]{32}")
    private val assets = mapOf(
        "cs.onnx" to "d4ab72f2a5112dd7a6c873f0ce660e185d37c573018f59be5cada33a202128d2",
        "cs.spm" to "8fae9e8aa32e637f4c8f27c1f65e8cf0bdeef8f7f113f9c87275dbecf96152a2",
        "en.onnx" to "460f0c72a1a4f4d9b9dcc07f9725be6f36b5a3762a7d210f730617f40386c588",
        "words.spm" to "d461765ae179566678c93091c5fa6f2984c31bbe990bf1aa62d92c64d91bc3f6",
    )
    private val blend = mapOf(
        "cs.onnx" to "9f3a70440fcef181e71e06f7c11739ecd496bd221d495c9cf516bce4831fa13d",
        "en.onnx" to "fc5910f598159fa5a47e91958f5aaee79ad8aa581a52ca20b4c7912758013c78",
    )

    private fun modelRoot(compact: Boolean) = if (compact) root.resolve("blend") else root.resolve("rain")

    private fun files(language: String) = if (language == "cs") listOf("cs.onnx", "cs.spm")
        else listOf("en.onnx", "words.spm")

    private fun describe(dir: File): LocalVoicePack {
        val tags = listOf("cs", "en").filter { dir.resolve("$it.npy").isFile }
        check(tags.isNotEmpty())
        return LocalVoicePack(
            dir.name, dir.resolve("name").readText(), tags,
            tags.sumOf { dir.resolve("$it.npy").length() },
            "", "", "", listOf("Pocket TTS"),
            requiredPackId = if (dir.resolve("catalog").isFile) {
                checkNotNull(PocketCatalog.forLanguage(tags.single())).id
            } else null,
        )
    }

    fun list(): List<LocalVoicePack> = synchronized(published) {
        if (!root.exists()) return emptyList()
        checkNotNull(root.listFiles()).filter { it.isDirectory && idPattern.matches(it.name) }
            .mapNotNull { dir ->
                // One incomplete directory must not prevent access to the other speakers.
                if (!dir.resolve("name").isFile || listOf("cs", "en").none { dir.resolve("$it.npy").isFile }) null
                else describe(dir)
            }.sortedBy { it.name.lowercase() }
    }

    private fun checkActive() {
        if (Thread.currentThread().isInterrupted) throw CancellationException("Import or playback stopped")
    }

    private fun copy(input: InputStream, target: File, max: Int) {
        val buffer = ByteArray(64 * 1024)
        var remaining = max
        target.outputStream().buffered().use { out ->
            while (true) {
                checkActive()
                val count = input.read(buffer)
                if (count < 0) break
                require(count > 0 && count <= remaining)
                remaining -= count
                out.write(buffer, 0, count)
            }
        }
        require(remaining < max)
    }

    private fun digest(file: File): String {
        val hash = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val bytes = ByteArray(128 * 1024)
            while (true) {
                checkActive()
                val size = input.read(bytes)
                if (size < 0) break
                hash.update(bytes, 0, size)
            }
        }
        return hash.digest().toHexString()
    }

    private fun verify(file: File, compact: Boolean) {
        val expected = if (compact && file.name in blend) blend.getValue(file.name) else assets.getValue(file.name)
        require(digest(file) == expected) { "Unrecognized Pocket asset" }
    }

    private fun unpack(stream: InputStream, stage: File): List<String> {
        val names = mutableSetOf<String>()
        ZipInputStream(stream).use { zip ->
            while (true) {
                val name = zip.nextEntry?.name ?: break
                require(names.add(name))
                val target = when (name) {
                    "voice.npy" -> "cs.npy"
                    "english.npy" -> "en.npy"
                    "shared.bin" -> name
                    in assets -> name
                    else -> throw IllegalArgumentException("Unexpected file in voice pack")
                }
                val out = stage.resolve(target)
                val limit = when {
                    name.endsWith(".onnx") -> 104_000_000
                    name == "shared.bin" -> 12_000_000
                    else -> 1_100_000
                }
                copy(zip, out, limit)
            }
        }
        val single = setOf("cs.onnx", "cs.spm", "voice.npy", "words.spm")
        val both = single + setOf("en.onnx", "english.npy")
        val compact = "shared.bin" in names
        val tags = when (names) {
            single -> listOf("cs")
            both, both + "shared.bin" -> listOf("cs", "en")
            else -> throw IllegalArgumentException("Incomplete Pocket pack")
        }
        for (name in names.intersect(assets.keys)) {
            val file = stage.resolve(name)
            if (compact && name in blend) restorePocketGraph(file, stage.resolve("shared.bin"))
            verify(file, compact)
        }
        return tags
    }

    /** The label never becomes a path. Derive the ID from the profiles, independent of ZIP order. */
    fun install(input: InputStream, label: String, language: String): LocalVoicePack = exclusive {
        val work = root.resolve("import")
        check(work.deleteRecursively() && work.mkdirs())
        try {
            val stream = input.buffered()
            stream.mark(8)
            val first = stream.read()
            stream.reset()
            val compact: Boolean
            var catalog = false
            val tags = if (first == 0x93) {
                if (language !in setOf("cs", "en")) throw MissingPocketModel()
                val local = listOf(false, true).firstOrNull { variant ->
                    files(language).all { modelRoot(variant).resolve(it).isFile }
                }
                compact = local == true
                if (local != null) {
                    files(language).forEach { verify(modelRoot(compact).resolve(it), compact) }
                } else {
                    val pack = PocketCatalog.forLanguage(language) ?: throw MissingPocketModel()
                    if (downloads == null || !downloads.installed(pack)) throw MissingPocketModel()
                    downloads.acquireVerified(pack).close()
                    catalog = true
                }
                copy(stream, work.resolve("$language.npy"), 1_100_000)
                listOf(language)
            } else unpack(stream, work).also { compact = work.resolve("shared.bin").exists() }
            val dir = work.resolve("speaker")
            check(dir.mkdir())
            if (compact) check(dir.resolve("blend").createNewFile())
            if (catalog) check(dir.resolve("catalog").createNewFile())
            tags.forEach { tag ->
                val data = work.resolve("$tag.npy")
                pocketProfile(data.readBytes())
                check(data.renameTo(dir.resolve(data.name)))
            }
            val id = speakerId(dir, tags)
            val display = label.substringBeforeLast('.').replace(Regex("[\\p{Cc}\\p{Cf}]"), "")
                .trim().take(64).ifBlank { "Pocket TTS ${id.takeLast(6)}" }
            dir.resolve("name").writeText(display)
            checkActive()
            synchronized(published) {
                // All writers share the playback lease. Each replacement is fully verified first.
                if (!catalog) {
                    val base = modelRoot(compact)
                    check(base.isDirectory || base.mkdir())
                    for (name in tags.flatMap(::files)) {
                        val file = work.resolve(name)
                        if (file.exists()) publish(file, base.resolve(name))
                    }
                }
                val destination = root.resolve(id)
                if (!destination.exists()) check(dir.renameTo(destination))
                describe(destination)
            }
        } finally {
            work.deleteRecursively()
            prune()
        }
    }

    private fun speakerId(dir: File, tags: List<String>): String {
        val variant = when {
            dir.resolve("catalog").isFile -> "catalog"
            dir.resolve("blend").isFile -> "blend"
            else -> "rain"
        }
        val key = tags.joinToString(prefix = "$variant:") {
            "$it:${digest(dir.resolve("$it.npy"))}"
        }
        return "pocket-" + MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).toHexString().take(32)
    }

    private fun prune() {
        val packs = list().filter { it.requiredPackId == null }.groupBy { root.resolve(it.id).resolve("blend").isFile }
        for (variant in listOf(false, true)) {
            val keep = packs[variant].orEmpty().flatMap { it.languages }.flatMap(::files).toSet()
            (assets.keys - keep).forEach { modelRoot(variant).resolve(it).delete() }
        }
    }

    fun remove(pack: LocalVoicePack) = exclusive {
        require(idPattern.matches(pack.id))
        synchronized(published) {
            val dir = root.resolve(pack.id)
            val trash = root.resolve("removed")
            check(trash.deleteRecursively() && dir.renameTo(trash))
            check(trash.deleteRecursively())
            prune()
        }
    }

    suspend fun removeDownload(pack: LocalVoicePack) = withContext(Dispatchers.IO) {
        exclusive {
            require(PocketCatalog.contains(pack))
            check(list().none { it.requiredPackId == pack.id }) { "A custom voice needs this download" }
            checkNotNull(downloads).remove(pack)
        }
    }

    suspend fun <T> withVoice(pack: LocalVoicePack, play: suspend (PocketVoice) -> T): T = exclusive {
        require(idPattern.matches(pack.id))
        val dir = root.resolve(pack.id)
        check(describe(dir) == pack && pack.id == speakerId(dir, pack.languages))
        fun profile(tag: String) = pocketProfile(dir.resolve("$tag.npy").readBytes())
        if (pack.requiredPackId != null) {
            val language = pack.languages.single()
            val base = checkNotNull(PocketCatalog.forLanguage(language))
            return@exclusive PocketCatalog.withVoice(checkNotNull(downloads), base, 0, profile(language), play)
        }
        val compact = dir.resolve("blend").isFile
        fun verified(name: String) = modelRoot(compact).resolve(name).also { verify(it, compact) }
        val encoders = pack.languages.associateWith { verified(if (it == "cs") "cs.spm" else "words.spm").readBytes() }
        PocketVoice(encoders, { verified("$it.onnx") }, ::profile).use { play(it) }
    }

    private inline fun <T> exclusive(block: () -> T): T {
        check(operation.tryLock()) { "Pocket voices are busy" }
        return try { block() } finally { operation.unlock() }
    }

    companion object {
        private val operation = Mutex()
        private val published = Any()
    }
}

internal class MissingPocketModel : IllegalStateException()

/** B3.4 interleaves spans of two files. Reconstruct in staging without a graph-sized heap buffer. */
internal fun restorePocketGraph(graph: File, shared: File) {
    val restored = graph.resolveSibling("reconstructed")
    val buffer = ByteArray(64 * 1024)
    fun InputStream.transfer(out: OutputStream, length: Long) {
        var left = length
        while (left > 0) {
            if (Thread.currentThread().isInterrupted) throw CancellationException()
            val size = read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
            require(size > 0)
            out.write(buffer, 0, size)
            left -= size
        }
    }
    var local = graph.length()
    var common = shared.length()
    require(common > 0 && local + common <= 104_000_000)
    DataInputStream(graph.inputStream().buffered()).use { data ->
        shared.inputStream().use { source ->
            restored.outputStream().buffered().use { out ->
                var spans = 0
                while (common > 0) {
                    require(++spans <= 256 && local >= 8)
                    val n = Integer.reverseBytes(data.readInt()).toLong()
                    val m = Integer.reverseBytes(data.readInt()).toLong()
                    require(n in 0..local - 8 && m in 1..common)
                    data.transfer(out, n)
                    source.transfer(out, m)
                    local -= n + 8
                    common -= m
                }
                data.transfer(out, local)
            }
        }
    }
    publish(restored, graph)
}

private fun publish(staged: File, target: File) {
    Files.move(staged.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
}

/** NPY 1.0, contiguous little-endian float32 frames, as written by the B3 packer. */
internal fun pocketProfile(bytes: ByteArray): FloatArray {
    require(bytes.size in 10..1_100_000 && bytes[0] == 0x93.toByte() &&
        String(bytes, 1, 7, Charsets.US_ASCII) == "NUMPY\u0001\u0000")
    val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    val size = data.getShort(8).toInt() and 0xffff
    require(size in 1..512 && 10 + size <= bytes.size)
    val header = String(bytes, 10, size, Charsets.US_ASCII).filterNot { it.isWhitespace() }
    val shape = Regex("""\{'descr':'<f4','fortran_order':False,'shape':\(1,(\d{1,3}),1024\),?\}""")
    val count = requireNotNull(shape.matchEntire(header)).groupValues[1].toInt()
    require(count in 1..252 && bytes.size == 10 + size + count * 4096)
    data.position(10 + size)
    val values = FloatArray(count * 1024)
    data.asFloatBuffer().get(values)
    require(values.all { it in -100f..100f } && values.any { it != 0f })
    return values
}
