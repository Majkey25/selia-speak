package cz.localvoice.app

import android.app.Activity
import android.os.Bundle
import android.text.InputType
import android.util.Log
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.webkit.WebView
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout

class ExternalEditorActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.getBooleanExtra(CLOSE_FIXTURE, false)) {
            finishAndRemoveTask()
            return
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        intent.getStringExtra(WEB_EDITOR_KIND)?.let {
            showWebEditor(it)
            return
        }
        val first = EditText(this).apply {
            id = android.R.id.custom
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setText("Before After")
            setSelection(7)
            if (intent.getBooleanExtra(DEFER_CLEANED_TEXT, false)) {
                accessibilityDelegate = PendingCleanupWrite()
            }
        }
        val second = EditText(this).apply {
            id = android.R.id.input
            setText("Unrelated field")
        }
        val idleBenchmark = intent.getBooleanExtra("idle_text_benchmark", false)
        if (idleBenchmark) {
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN or
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(first)
            addView(second)
            if (idleBenchmark) addView(Button(context).apply {
                text = "Run fixture updates"
                setOnClickListener {
                    isEnabled = false
                    repeat(40) { index ->
                        first.postDelayed({
                            if (first.isAttachedToWindow) {
                                first.setText("Fixture update $index")
                                if (index == 39) Log.i("SeliaSpeakQA", "idle_external_updates=40")
                            }
                        }, index * 150L)
                    }
                }
            })
        })
        first.requestFocus()
        if (!idleBenchmark) {
            first.post {
                getSystemService(InputMethodManager::class.java).showSoftInput(first, InputMethodManager.SHOW_IMPLICIT)
            }
        }
    }

    private fun showWebEditor(kind: String) {
        val markup = when (kind) {
            "input" -> "<input id='editor' aria-label='Fixture editor' type='text' value='Before After'>"
            "textarea" -> "<textarea id='editor' aria-label='Fixture editor'>Before After</textarea>"
            "rich" -> "<div id='editor' aria-label='Fixture editor' contenteditable='true'><b>Before </b><i>After</i></div>"
            "textbox" -> "<div id='editor' aria-label='Fixture editor' contenteditable='true' role='textbox'><b>Before </b><i>After</i></div>"
            else -> error("Unknown WebView editor")
        }
        val web = WebView(this).apply {
            importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO
            settings.javaScriptEnabled = true
            settings.blockNetworkLoads = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
        }
        setContentView(web)
        web.loadDataWithBaseURL(null, """
            <!doctype html><meta name="viewport" content="width=device-width, initial-scale=1">
            <style>body { padding-top:72px } #editor,input { display:block; box-sizing:border-box; width:100%; min-height:54px;
                margin-bottom:12px; border:1px solid; font:20px sans-serif; }</style>
            $markup
            <input id="secret" type="password" aria-label="Fixture password" value="synthetic" autocomplete="off">
            <button type="button" id="inspect">Check fixture</button><p id="status"></p>
            <script>
                const editor = document.getElementById('editor');
                const value = () => editor.isContentEditable ? editor.innerText : editor.value;
                const originalMarkup = editor.innerHTML;
                const originalText = value();
                editor.addEventListener('click', () => {
                    if (editor.isContentEditable) {
                        getSelection().collapse(editor.querySelector('b').firstChild, 7);
                    } else {
                        editor.setSelectionRange(7, 7);
                    }
                }, {once: true});
                document.getElementById('inspect').addEventListener('click', () => {
                    document.getElementById('status').textContent =
                        originalMarkup === editor.innerHTML && originalText === value() ? 'Fixture unchanged' : 'Fixture changed';
                });
            </script>
        """, "text/html", "UTF-8", null)
    }

    companion object {
        const val WEB_EDITOR_KIND = "web_editor_kind"
        const val CLOSE_FIXTURE = "close_fixture"
        const val DEFER_CLEANED_TEXT = "defer_cleaned_text"
        const val CLEANED_TEXT_PENDING = "Cleaned text pending"
        const val CLEANED_TEXT_RELEASED = "Cleaned text released"
    }
}
