package cz.localvoice.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.core.graphics.toColorInt

/** Keep input focus and the keyboard in the original app, even during review. */
internal class WritingPanel(
    private val context: Context,
    dark: Boolean,
    val target: FieldSnapshot,
    private val onClose: () -> Unit,
    private val onRecord: (LocalRecording) -> Unit,
    private val onRewrite: (WritingAction) -> Unit,
    private val onReplace: (String) -> Unit,
) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private val metrics get() = context.resources.displayMetrics
    private val ink = (if (dark) "#F1F4FC" else "#14213B").toColorInt()
    private val surface = (if (dark) "#192338" else "#FAFBFF").toColorInt()
    private val accent = (if (dark) "#AEC9FF" else "#1F50C0").toColorInt()
    private val tint = (if (dark) "#2B3C5C" else "#E6EEFF").toColorInt()
    private val content = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val scroll = ScrollView(context).apply { addView(content) }
    private val selected = target.selectedText.isNotEmpty()
    private val params = WindowManager.LayoutParams(
        minOf(dp(360), metrics.widthPixels - dp(20)), WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        x = (metrics.widthPixels - width) / 2
        y = dp(12)
        softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
    }
    private val panel = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(surface, 24)
        setPadding(dp(12), dp(6), dp(12), dp(12))
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(label(R.string.writing_title).apply {
                textSize = 19f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                installDrag(this)
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(ImageButton(context).apply {
                setImageResource(R.drawable.ic_collapse)
                setColorFilter(ink)
                background = rounded(tint, 24)
                contentDescription = context.getString(R.string.writing_minimize)
                setOnClickListener { onClose() }
            }, dp(48), dp(48))
        })
        addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f))
    }

    fun show() {
        menu()
        wm.addView(panel, params)
    }

    fun dismiss() {
        if (panel.isAttachedToWindow || panel.parent != null) wm.removeViewImmediate(panel)
    }

    fun menu(@StringRes message: Int? = null) {
        clear()
        panel.accessibilityPaneTitle = context.getString(message ?: R.string.writing_title)
        message?.let { content.addView(label(it)) }
        row(button(R.string.writing_natural, true) { onRecord(LocalRecording.NATURAL) },
            button(R.string.writing_verbatim) { onRecord(LocalRecording.VERBATIM) })
        if (target.writingSource.isBlank() || target.facts.copyOnly || !target.facts.supportsSetText) {
            content.addView(label(if (target.facts.copyOnly || !target.facts.supportsSetText)
                R.string.unsupported_field else R.string.writing_empty))
            return
        }
        if (target.writingSource.length > WritingAction.MAX_CHARS) {
            content.addView(label(R.string.writing_long))
            return
        }
        content.addView(label(if (selected) R.string.writing_selection else R.string.writing_field))
        row(button(R.string.writing_voice, true) { onRecord(LocalRecording.INSTRUCTION) },
            action(WritingAction.PROOFREAD))
        row(action(WritingAction.REPHRASE), button(R.string.writing_spacing) {
            review(tidySpacing(target.writingSource))
        })
        row(action(WritingAction.PROFESSIONAL), action(WritingAction.CASUAL))
        row(action(WritingAction.CONCISE), action(WritingAction.EXPRESSIVE))
        row(action(WritingAction.ENGLISH), action(WritingAction.CZECH))
    }

    fun working() {
        clear()
        panel.keepScreenOn = true
        panel.accessibilityPaneTitle = context.getString(R.string.writing_progress)
        content.addView(label(R.string.writing_progress))
        row(button(R.string.cancel) { onClose() })
    }

    fun review(proposal: String, proofread: Boolean = false) {
        if (proposal == target.writingSource.trim()) return menu(R.string.writing_same)
        // The menu contains no field text. Keep the proposal out of screenshots and recent tasks.
        if (params.flags and WindowManager.LayoutParams.FLAG_SECURE == 0) {
            params.flags = params.flags or WindowManager.LayoutParams.FLAG_SECURE
            wm.updateViewLayout(panel, params)
        }
        clear()
        panel.accessibilityPaneTitle = context.getString(R.string.writing_review)
        val edits = Proofreading(target.writingSource.trim(), proposal)
        val preview = label(R.string.writing_review).apply {
            text = proposal
            textSize = 17f
            background = rounded(tint, 12)
        }
        content.addView(label(R.string.writing_review))
        content.addView(preview)
        if (proofread && edits.changes.isNotEmpty()) {
            content.addView(label(R.string.writing_choices))
            edits.changes.forEach { index ->
                content.addView(CheckBox(context).apply {
                    text = edits.label(index)
                    setTextColor(ink)
                    buttonTintList = ColorStateList.valueOf(accent)
                    minHeight = dp(48)
                    isChecked = true
                    setOnCheckedChangeListener { _, _ ->
                        edits.toggle(index)
                        preview.text = edits.text()
                    }
                })
            }
        }
        row(button(if (selected) R.string.writing_apply_selection else R.string.writing_apply_field, true) {
            val result = edits.text()
            if (result == target.writingSource.trim()) menu(R.string.writing_same) else onReplace(result)
        })
        row(button(R.string.back) { menu() }, button(R.string.cancel) { onClose() })
    }

    private fun clear() {
        panel.keepScreenOn = false
        content.removeAllViews()
        scroll.scrollTo(0, 0)
    }

    private fun label(@StringRes id: Int) = TextView(context).apply {
        setText(id)
        textSize = 14f
        setTextColor(ink)
        setPadding(dp(10), dp(9), dp(10), dp(9))
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }

    private fun row(vararg buttons: Button) {
        content.addView(LinearLayout(context).apply {
            buttons.forEach {
                addView(it, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply {
                    setMargins(dp(3), dp(3), dp(3), dp(3))
                })
            }
        })
    }

    private fun action(action: WritingAction) = button(action.label) { onRewrite(action) }

    private fun button(@StringRes id: Int, primary: Boolean = false, click: () -> Unit) = Button(context).apply {
        isAllCaps = false
        setText(id)
        textSize = 14f
        minHeight = dp(48)
        setPadding(dp(6), dp(6), dp(6), dp(6))
        setTextColor(if (primary) surface else ink)
        background = RippleDrawable(ColorStateList.valueOf(0x337F92AD), rounded(if (primary) accent else tint, 16), null)
        stateListAnimator = null
        setOnClickListener { click() }
    }

    @SuppressLint("ClickableViewAccessibility") // Dragging the heading only moves the window.
    private fun installDrag(view: View) {
        var dx = 0f
        var dy = 0f
        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dx = params.x - event.rawX
                    dy = params.y - event.rawY
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = (event.rawX + dx).toInt().coerceIn(0, (metrics.widthPixels - panel.width).coerceAtLeast(0))
                    params.y = (event.rawY + dy).toInt().coerceIn(0, (metrics.heightPixels - panel.height).coerceAtLeast(0))
                    wm.updateViewLayout(panel, params)
                }
            }
            true
        }
    }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    private fun dp(value: Int) = (value * metrics.density).toInt()
}
