package cz.localvoice.app

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.text.InputFilter
import android.text.InputType
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import androidx.core.widget.doAfterTextChanged

class OverlayPowerEditorActivity : Activity() {
    private lateinit var editor: EditText
    private var deferWrite = false
    private var rejectWrite = false
    private var deferWriteDelayMs = 0L
    private var deferredWrite: Bundle? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.getBooleanExtra(CLOSE, false)) {
            finishAndRemoveTask()
            return
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply { screenBrightness = 0.35f }
        editor = EditText(this).apply {
            id = android.R.id.custom
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setSingleLine(!intent.getBooleanExtra(MULTILINE, false))
            intent.getIntExtra(MAX_TEXT_LENGTH, -1).takeIf { it >= 0 }?.let { limit ->
                filters = arrayOf(InputFilter.LengthFilter(limit))
            }
            hint = "Power benchmark"
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            isSaveEnabled = false
            if (intent.getBooleanExtra(AUDIT_TEXT, false)) {
                doAfterTextChanged { text ->
                    Log.i("SeliaSpeakQA", "editor_update elapsed_ms=${SystemClock.elapsedRealtime()} text=$text")
                }
            }
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean {
                    if (rejectWrite && action == AccessibilityNodeInfo.ACTION_SET_TEXT) {
                        rejectWrite = false
                        @Suppress("DEPRECATION") // Confirms that the attempted write reached the editor.
                        editor.announceForAccessibility(WRITE_REJECTED)
                        return false
                    }
                    if (deferWrite && action == AccessibilityNodeInfo.ACTION_SET_TEXT && args != null) {
                        deferWrite = false
                        val pending = Bundle(args)
                        deferredWrite = pending
                        @Suppress("DEPRECATION") // Lets the runner press Stop while the write is still pending.
                        editor.announceForAccessibility(WRITE_DEFERRED)
                        if (deferWriteDelayMs > 0) editor.postDelayed({
                            if (!isFinishing && !isDestroyed && deferredWrite === pending) releaseWrite()
                        }, deferWriteDelayMs)
                        return true
                    }
                    return super.performAccessibilityAction(host, action, args)
                }
            }
        }
        setContentView(editor)
        editor.requestFocus()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && ::editor.isInitialized) getSystemService(InputMethodManager::class.java)
            .showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT)
    }

    @Suppress("DEPRECATION") // The debug announcement synchronizes the instrumentation action.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        when {
            intent.getBooleanExtra(CLOSE, false) -> finishAndRemoveTask()
            intent.hasExtra(KEYBOARD_VISIBLE) -> {
                val keyboard = getSystemService(InputMethodManager::class.java)
                if (intent.getBooleanExtra(KEYBOARD_VISIBLE, false)) {
                    keyboard.showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT)
                } else {
                    keyboard.hideSoftInputFromWindow(editor.windowToken, 0)
                }
            }
            intent.getBooleanExtra(REJECT_WRITE, false) -> {
                rejectWrite = true
                editor.announceForAccessibility(REJECT_WRITE)
            }
            intent.getBooleanExtra(DEFER_WRITE, false) -> {
                deferWrite = true
                deferWriteDelayMs = intent.getLongExtra(DEFER_WRITE_DELAY_MS, 0L)
                editor.announceForAccessibility(DEFER_WRITE)
            }
            intent.getBooleanExtra(RELEASE_WRITE, false) -> releaseWrite()
        }
    }

    @Suppress("DEPRECATION") // The debug announcement reports that the deferred write reached the editor.
    private fun releaseWrite() {
        val arguments = checkNotNull(deferredWrite) { "No accepted editor write to release" }
        deferredWrite = null
        check(editor.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments))
        editor.announceForAccessibility(RELEASE_WRITE)
    }

    companion object {
        const val AUDIT_TEXT = "audit_power_editor_text"
        const val CLOSE = "close_power_editor"
        const val KEYBOARD_VISIBLE = "power_editor_keyboard_visible"
        const val MULTILINE = "power_editor_multiline"
        const val MAX_TEXT_LENGTH = "power_editor_max_text_length"
        const val REJECT_WRITE = "reject_next_test_editor_write"
        const val WRITE_REJECTED = "test_editor_write_rejected"
        const val DEFER_WRITE = "defer_next_test_editor_write"
        const val WRITE_DEFERRED = "test_editor_write_deferred"
        const val DEFER_WRITE_DELAY_MS = "release_test_editor_write_after_ms"
        const val RELEASE_WRITE = "release_deferred_test_editor_write"
    }
}
