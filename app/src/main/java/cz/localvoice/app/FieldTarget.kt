package cz.localvoice.app

import android.text.InputType
import android.view.accessibility.AccessibilityNodeInfo

data class FieldFacts(
    val packageName: String,
    val windowId: Int,
    val viewId: String?,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val text: String,
    val selectionStart: Int,
    val selectionEnd: Int,
    val editable: Boolean,
    val enabled: Boolean,
    val visible: Boolean,
    val password: Boolean,
    val inputType: Int,
    val className: String? = null,
    val supportsSetText: Boolean = false,
    val node: AccessibilityNodeInfo? = null,
    val copyOnly: Boolean = false,
)

data class FieldSnapshot(
    val facts: FieldFacts,
    val selectedText: String,
) {
    companion object {
        fun from(facts: FieldFacts): FieldSnapshot {
            require(facts.text.length <= MAX_ACCESSIBILITY_TEXT_CHARS) { "Field is too long" }
            val selectionVisible = facts.selectionEnd <= facts.text.length
            require(facts.selectionStart in 0..facts.selectionEnd && (selectionVisible || facts.copyOnly)) {
                "Invalid field selection"
            }
            return FieldSnapshot(
                facts = facts,
                selectedText = if (selectionVisible) facts.text.substring(facts.selectionStart, facts.selectionEnd) else "",
            )
        }
    }
}

object FieldTargetPolicy {
    fun isSupported(facts: FieldFacts, excludedPackages: Set<String>): Boolean {
        val inputClass = facts.inputType and InputType.TYPE_MASK_CLASS
        val variation = facts.inputType and InputType.TYPE_MASK_VARIATION
        val passwordVariation = inputClass == InputType.TYPE_CLASS_TEXT && when (variation) {
            InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            -> true
            else -> false
        }
        // Compose exposes editable text without populating AccessibilityNodeInfo.inputType.
        val compatibleText = facts.inputType == InputType.TYPE_NULL &&
            facts.className == "android.widget.EditText" && facts.supportsSetText
        return facts.editable && facts.enabled && facts.visible && !facts.password &&
            !passwordVariation && facts.packageName !in excludedPackages &&
            (inputClass == InputType.TYPE_CLASS_TEXT || compatibleText)
    }

    fun isFresh(snapshot: FieldSnapshot, current: FieldFacts): Boolean = snapshot.facts.copy(
        left = current.left, top = current.top, right = current.right, bottom = current.bottom,
    ) == current
}

internal const val MAX_ACCESSIBILITY_TEXT_CHARS = 100_000
// Android can clip a snapshot one code unit earlier to keep a surrogate pair intact.
internal const val MAX_FIELD_CHARS = MAX_ACCESSIBILITY_TEXT_CHARS - 2
