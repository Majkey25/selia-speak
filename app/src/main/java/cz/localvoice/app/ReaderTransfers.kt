package cz.localvoice.app

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.io.EOFException
import java.util.zip.ZipException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** One reader operation at a time, independent of the current Activity instance. */
internal class ReaderTransfers : ViewModel() {
    private var job: Job? = null
    var busy by mutableStateOf(false)
        private set
    var packId by mutableStateOf<String?>(null)
        private set
    var progress by mutableStateOf<Pair<Long, Long>?>(null)
        private set
    var failure by mutableStateOf<Int?>(null)
        private set
    var missingBytes by mutableStateOf(0L)
        private set
    var revision by mutableIntStateOf(0)
        private set
    private var importedId: String? = null

    fun cancel() = job?.cancel()

    fun clearFailure() {
        failure = null
    }

    fun consumeImport(selectedId: String?): Boolean {
        val selected = importedId != null && importedId == selectedId
        importedId = null
        return selected
    }

    fun install(context: Context, pack: LocalVoicePack, speaker: Int, expected: ReaderConfig) {
        val app = context.applicationContext
        start(pack.id) {
            LocalVoices.install(app, pack) { current, total -> progress = current to total }
            if (PocketCatalog.contains(pack)) {
                currentCoroutineContext().ensureActive()
                ReaderSettings.selectLocal(app, expected, pack.id, pack.languages.single(), speaker)
            }
        }
    }

    fun importVoice(context: Context, uri: Uri, language: String, expected: ReaderConfig) {
        val app = context.applicationContext
        start(null) {
            val pack = app.contentResolver.importPocket(PocketStore(app), uri, language)
            currentCoroutineContext().ensureActive()
            val tag = language.takeIf { it in pack.languages } ?: pack.languages.first()
            val saved = ReaderSettings.selectLocal(app, expected, pack.id, tag, 0)
            if (saved.packId == pack.id && saved.language == tag) importedId = pack.id
        }
    }

    internal fun start(id: String?, work: suspend () -> Unit) {
        if (busy) return
        busy = true
        packId = id
        progress = null
        failure = null
        job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                work()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failure = when {
                    id != null && e is InsufficientModelStorage -> {
                        missingBytes = e.missingBytes
                        R.string.download_storage_error
                    }
                    id != null -> R.string.download_error
                    e is MissingPocketModel -> R.string.pocket_model_required
                    e is IllegalArgumentException || e is ZipException || e is EOFException -> R.string.pocket_invalid
                    else -> R.string.pocket_inaccessible
                }
            } finally {
                job = null
                busy = false
                revision++
            }
        }
        job?.start()
    }
}
