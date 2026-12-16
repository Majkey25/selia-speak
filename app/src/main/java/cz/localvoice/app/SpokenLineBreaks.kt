package cz.localvoice.app

import android.text.InputType

/** Interpret only commands between two pieces of dictated text, once the hypothesis is final. */
internal object SpokenLineBreaks {
    private val command = Regex(
        """(?<=[\p{L}\p{M}\p{N}.!?:,;])[\p{Zs}\t]+(?:new[\p{Zs}\t]+(line|paragraph)|nový[\p{Zs}\t]+(řádek|odstavec))[,.]?[\p{Zs}\t]+(?=[\p{L}\p{N}])""",
        RegexOption.IGNORE_CASE,
    )

    fun apply(text: String, field: FieldFacts): String {
        val type = field.inputType
        if (field.copyOnly || field.password || type and InputType.TYPE_TEXT_FLAG_MULTI_LINE == 0 ||
            !isProseField(type)) return text
        return command.replace(text) { match ->
            if (match.groupValues[1].equals("paragraph", ignoreCase = true) ||
                match.groupValues[2].equals("odstavec", ignoreCase = true)) "\n\n" else "\n"
        }
    }
}

internal fun isProseField(inputType: Int): Boolean =
    inputType and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_TEXT &&
        when (inputType and InputType.TYPE_MASK_VARIATION) {
            InputType.TYPE_TEXT_VARIATION_NORMAL, InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE,
            InputType.TYPE_TEXT_VARIATION_LONG_MESSAGE, InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT -> true
            else -> false
        }
