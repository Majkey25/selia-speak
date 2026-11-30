package cz.localvoice.app

import android.app.Activity
import android.os.Bundle
import android.text.InputType
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout

class ExternalEditorActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val first = EditText(this).apply {
            id = android.R.id.custom
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setText("Before After")
            setSelection(7)
        }
        val second = EditText(this).apply {
            id = android.R.id.input
            setText("Unrelated field")
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(first)
            addView(second)
        })
        first.requestFocus()
        first.post {
            getSystemService(InputMethodManager::class.java).showSoftInput(first, InputMethodManager.SHOW_IMPLICIT)
        }
    }
}
