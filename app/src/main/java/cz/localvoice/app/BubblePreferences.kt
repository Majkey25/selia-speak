package cz.localvoice.app

import android.content.res.Configuration
import kotlin.math.roundToInt

data class BubblePreferences(
    val sizePercent: Int = DEFAULT_SIZE,
    val opacityPercent: Int = DEFAULT_OPACITY,
) {
    companion object {
        val sizes = listOf(70, 85, 100, 115)
        val opacities = listOf(20, 40, 60, 80, 100)

        fun from(sizePercent: Int, opacityPercent: Int): BubblePreferences = BubblePreferences(
            sizePercent = sizePercent.takeIf { it in sizes } ?: DEFAULT_SIZE,
            opacityPercent = opacityPercent.takeIf { it in opacities } ?: DEFAULT_OPACITY,
        )

        private const val DEFAULT_SIZE = 85
        private const val DEFAULT_OPACITY = 80
    }
}

internal enum class BubbleOrientation {
    PORTRAIT, LANDSCAPE;

    companion object {
        fun from(configuration: Configuration) =
            if (configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) LANDSCAPE else PORTRAIT
    }
}

/** Coordinates are relative to the space the entire button can travel. */
internal data class BubblePosition(val horizontal: Float, val vertical: Float) {
    fun x(max: Int) = (horizontal * max).roundToInt()
    fun y(max: Int) = (vertical * max).roundToInt()

    companion object {
        fun fromPixels(x: Int, y: Int, maxX: Int, maxY: Int) =
            BubblePosition(fraction(x, maxX), fraction(y, maxY))

        private fun fraction(value: Int, max: Int) = if (max <= 0) 0f else value.coerceIn(0, max).toFloat() / max
    }
}

internal fun BubblePreferences.visualDiameterPx(density: Float): Int = (58 * density).toInt() * sizePercent / 100

internal fun BubblePreferences.diameterPx(density: Float): Int = maxOf((48 * density).toInt(), visualDiameterPx(density))
