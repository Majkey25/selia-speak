package cz.localvoice.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Downloads survive a configuration change but stop when the dashboard is closed. */
internal class ModelDownloads : ViewModel() {
    data class Progress(val complete: Long, val total: Long) {
        val fraction: Float get() = if (total > 0) (complete.toDouble() / total).toFloat().coerceIn(0f, 1f) else 0f
    }

    data class Failure(val missingBytes: Long?)

    private val jobs = mutableMapOf<String, Job>()
    private val progress = mutableStateMapOf<String, Progress>()
    private val failures = mutableStateMapOf<String, Failure>()
    var pendingCleanupModels by mutableStateOf<Set<ModelSpec>>(emptySet())
        private set

    operator fun get(id: String): Progress? = progress[id]

    fun cancel(id: String) {
        jobs[id]?.cancel()
    }

    fun failure(id: String): Failure? = failures[id]

    fun clearFailure(id: String) {
        failures.remove(id)
    }

    fun takeCleanupModels(): Set<ModelSpec> = pendingCleanupModels.also { pendingCleanupModels = emptySet() }

    fun start(repository: ModelRepository, model: ModelSpec, savedBytes: Long) {
        val id = model.id
        if (id in jobs) return
        clearFailure(id)
        progress[id] = Progress(savedBytes, model.totalBytes)
        lateinit var job: Job
        job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                repository.download(model) { complete, total ->
                    viewModelScope.launch {
                        if (job.isActive && jobs[id] === job) progress[id] = Progress(complete, total)
                    }
                }
                if (model.role == ModelRole.SEMANTIC) pendingCleanupModels += model
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                failures[id] = Failure((error as? InsufficientModelStorage)?.missingBytes)
            } finally {
                progress.remove(id)
                jobs.remove(id)
            }
        }
        jobs[id] = job
        job.start()
    }
}
