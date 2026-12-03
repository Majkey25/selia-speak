package cz.localvoice.app

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

// Test-only power subtraction from a separate background recording. Each instance is used serially.
internal class SpectralNoiseFilter(private val checkpoint: () -> Unit) {
    private val real = DoubleArray(SIZE)
    private val imaginary = DoubleArray(SIZE)
    private val window = DoubleArray(SIZE) { 0.5 - 0.5 * cos(2 * PI * it / SIZE) }
    private val reversed = IntArray(SIZE) { Integer.reverse(it) ushr (32 - Integer.numberOfTrailingZeros(SIZE)) }
    private val cosines = DoubleArray(HOP) { cos(2 * PI * it / SIZE) }
    private val sines = DoubleArray(HOP) { sin(2 * PI * it / SIZE) }

    fun profile(background: FloatArray, gain: Double = 1.0): DoubleArray {
        require(background.size >= SIZE && gain.isFinite() && gain >= 0)
        val power = DoubleArray(SIZE)
        var frames = 0
        for (start in 0..background.size - SIZE step HOP) {
            load(background, start)
            for (bin in power.indices) power[bin] += powerAt(bin)
            frames++
        }
        val scale = gain * gain / frames
        for (bin in power.indices) power[bin] *= scale
        return power
    }

    fun apply(input: FloatArray, backgroundPower: DoubleArray): FloatArray {
        require(backgroundPower.size == SIZE)
        val output = DoubleArray(input.size)
        val normalization = DoubleArray(input.size)
        for (start in -HOP until input.size step HOP) {
            load(input, start)
            for (bin in real.indices) {
                val power = powerAt(bin)
                val gain = sqrt((1 - backgroundPower[bin] / power.coerceAtLeast(1e-12)).coerceAtLeast(0.01))
                real[bin] *= gain
                imaginary[bin] *= gain
            }
            transform(inverse = true)
            for (sample in maxOf(0, -start) until minOf(SIZE, input.size - start)) {
                output[start + sample] += real[sample] * window[sample] / SIZE
                normalization[start + sample] += window[sample] * window[sample]
            }
        }
        return FloatArray(output.size) { (output[it] / normalization[it]).coerceIn(-1.0, 1.0).toFloat() }
    }

    private fun load(input: FloatArray, start: Int) {
        checkpoint()
        for (sample in real.indices) real[sample] = input.getOrElse(start + sample) { 0f } * window[sample]
        imaginary.fill(0.0)
        transform(inverse = false)
    }

    private fun powerAt(bin: Int): Double = real[bin] * real[bin] + imaginary[bin] * imaginary[bin]

    private fun transform(inverse: Boolean) {
        for (left in reversed.indices) {
            val right = reversed[left]
            if (left < right) {
                val realLeft = real[left]
                val imaginaryLeft = imaginary[left]
                real[left] = real[right]
                imaginary[left] = imaginary[right]
                real[right] = realLeft
                imaginary[right] = imaginaryLeft
            }
        }
        var width = 2
        while (width <= SIZE) {
            val half = width / 2
            val step = SIZE / width
            for (start in 0 until SIZE step width) {
                for (offset in 0 until half) {
                    val left = start + offset
                    val right = left + half
                    val cosine = cosines[offset * step]
                    val sine = sines[offset * step] * if (inverse) 1 else -1
                    val realRight = real[right] * cosine - imaginary[right] * sine
                    val imaginaryRight = real[right] * sine + imaginary[right] * cosine
                    real[right] = real[left] - realRight
                    imaginary[right] = imaginary[left] - imaginaryRight
                    real[left] += realRight
                    imaginary[left] += imaginaryRight
                }
            }
            width *= 2
        }
    }

    private companion object {
        const val SIZE = 512
        const val HOP = SIZE / 2
    }
}
