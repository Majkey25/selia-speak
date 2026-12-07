package cz.localvoice.app

// Fixed letter scale for one published WER/CER percentage. It grades the measurement, not the model.
enum class AccuracyGrade(val maxErrorRate: Double) {
    A(5.0), B(10.0), C(20.0), D(30.0), E(50.0), F(Double.POSITIVE_INFINITY);

    companion object {
        fun of(result: ModelBenchmark): AccuracyGrade = entries.first { result.errorRate <= it.maxErrorRate }
    }
}

// A language filter shows only that language. Without one, the first preferred language with a result wins,
// then the first published result, which the UI labels with its own language.
fun headlineBenchmark(benchmarks: List<ModelBenchmark>, filter: String?, preferred: List<String>): ModelBenchmark? =
    if (filter != null) benchmarks.firstOrNull { it.language == filter }
    else preferred.firstNotNullOfOrNull { language -> benchmarks.firstOrNull { it.language == language } }
        ?: benchmarks.firstOrNull()

fun comparableBenchmarks(models: List<ModelSpec>, language: String): Map<String, ModelBenchmark> =
    comparableBenchmarks(models, language) { Triple(it.metric, it.dataset, it.methodology) }

fun comparableDecodeBenchmarks(models: List<ModelSpec>, language: String): Map<String, ModelBenchmark> =
    comparableBenchmarks(models, language) { result ->
        result.decodeSpeed?.let { Triple(it.device to it.decodesPerClip, result.dataset, result.methodology) }
    }

private fun <Protocol : Any> comparableBenchmarks(
    models: List<ModelSpec>,
    language: String,
    protocol: (ModelBenchmark) -> Protocol?,
): Map<String, ModelBenchmark> = models
    .flatMap { model ->
        model.benchmarks.filter { it.language == language }.mapNotNull { result ->
            protocol(result)?.let { it to (model.id to result) }
        }
    }
    .groupBy({ it.first }, { it.second })
    .values.map { it.toMap() }
    .maxByOrNull { it.size }
    ?.takeIf { it.size >= 2 }.orEmpty()

// The lowest error among comparable measurements for one language. Unmeasured models are never recommended.
fun recommendedSpeechModel(models: List<ModelSpec>, language: String): String? =
    comparableBenchmarks(models.filter { it.role == ModelRole.ASR }, language).minByOrNull { it.value.errorRate }?.key
