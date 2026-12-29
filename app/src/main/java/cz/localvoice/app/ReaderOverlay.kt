package cz.localvoice.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.StringRes
import kotlin.math.roundToInt

/** A single non-focusable window. Picking consumes the tap without clicking the underlying app. */
internal class ReaderOverlay(
    private val context: Context,
    private val onOpen: () -> Unit,
    private val onAll: () -> Unit,
    private val onPick: () -> Unit,
    private val onPoint: (Point) -> Unit,
    private val onCancel: () -> Unit,
) {
    enum class Mode { HIDDEN, IDLE, MENU, PICK, PLAYING }

    private val wm = context.getSystemService(WindowManager::class.java)
    private val metrics get() = context.resources.displayMetrics
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var position = BubblePosition(0.03f, 0.42f)
    private var window: View? = null
    var mode = Mode.HIDDEN
        private set

    fun show(next: Mode): Boolean {
        if (next == mode) return true
        window?.let(wm::removeViewImmediate)
        window = null
        mode = Mode.HIDDEN
        if (next == Mode.HIDDEN) return true
        val floating = next == Mode.IDLE || next == Mode.PLAYING
        val size = if (floating) dp(50) else MATCH_PARENT
        val params = WindowManager.LayoutParams(
            size, size, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT,
        )
        if (next == Mode.PLAYING) params.flags = params.flags or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        val content = when (next) {
            Mode.MENU -> menu()
            Mode.PICK -> picker()
            else -> bubble(params, next == Mode.PLAYING)
        }
        try {
            wm.addView(content, params)
        } catch (_: WindowManager.BadTokenException) {
            // The accessibility connection can disappear between a tap and adding the next view.
            return false
        } catch (_: WindowManager.InvalidDisplayException) {
            return false
        }
        window = content
        mode = next
        return true
    }

    private fun menu() = FrameLayout(context).apply {
        setBackgroundColor(0x55000000)
        setOnClickListener { onCancel() }
        val choices = panel().apply {
            addView(action(R.string.reader_all, onAll))
            addView(action(R.string.reader_from, onPick))
            addView(action(R.string.reader_cancel, onCancel))
        }
        val scroll = ScrollView(context).apply { addView(choices) }
        addView(scroll, FrameLayout.LayoutParams(dp(280).coerceAtMost(metrics.widthPixels - dp(16)),
            WRAP_CONTENT, Gravity.CENTER))
    }

    @SuppressLint("ClickableViewAccessibility") // Physical coordinates are required here. Read screen is a separate action.
    private fun picker() = FrameLayout(context).apply {
        val placement = FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = dp(12)
            bottomMargin = dp(12)
        }
        val instructions = panel().apply {
            addView(TextView(context).apply {
                setText(R.string.reader_pick)
                setTextColor(Color.WHITE)
                setPadding(dp(12), dp(8), dp(12), dp(4))
                gravity = Gravity.CENTER
                textSize = 16f
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            })
            val move = action(R.string.reader_move_up) { button ->
                val toTop = placement.gravity and Gravity.VERTICAL_GRAVITY_MASK == Gravity.BOTTOM
                placement.gravity = Gravity.CENTER_HORIZONTAL or (if (toTop) Gravity.TOP else Gravity.BOTTOM)
                layoutParams = placement
                button.setText(if (toTop) R.string.reader_move_down else R.string.reader_move_up)
            }
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER
                addView(move)
                addView(action(R.string.reader_cancel, onCancel))
            })
        }
        addView(instructions, placement)
        var down: Point? = null
        setOnTouchListener { _, event ->
            val x = event.rawX.roundToInt()
            val y = event.rawY.roundToInt()
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> down = Point(x, y)
                MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                    val start = down
                    if (start == null || kotlin.math.abs(x - start.x) > slop || kotlin.math.abs(y - start.y) > slop) {
                        down = null
                    } else if (event.actionMasked == MotionEvent.ACTION_UP) {
                        down = null
                        onPoint(start)
                    }
                }
                else -> down = null
            }
            true
        }
    }

    private fun panel() = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            setColor(Color.rgb(25, 34, 52))
            cornerRadius = dp(20).toFloat()
        }
        isClickable = true
        setPadding(dp(8), dp(8), dp(8), dp(8))
        elevation = dp(6).toFloat()
    }

    private fun action(@StringRes label: Int, handler: () -> Unit): Button =
        action(label) { _: Button -> handler() }

    private fun action(@StringRes label: Int, handler: (Button) -> Unit): Button =
        Button(context, null, android.R.attr.borderlessButtonStyle).apply {
            setText(label)
            setTextColor(Color.WHITE)
            isAllCaps = false
            minHeight = dp(48)
            setOnClickListener { handler(this) }
        }

    @Suppress("RtlHardcoded") // Drag coordinates are measured from the physical left.
    @SuppressLint("ClickableViewAccessibility")
    private fun bubble(params: WindowManager.LayoutParams, playing: Boolean): BubbleView {
        val limitX = (metrics.widthPixels - params.width).coerceAtLeast(0)
        val limitY = (metrics.heightPixels - params.height - dp(32)).coerceAtLeast(0)
        params.gravity = Gravity.TOP or Gravity.LEFT
        params.x = position.x(limitX)
        params.y = position.y(limitY)
        return BubbleView(context).apply {
            if (playing) show(R.drawable.ic_stop, Color.rgb(179, 38, 30), R.string.reader_stop)
            else show(R.drawable.ic_read_aloud, Color.rgb(9, 107, 104), R.string.reader_button)
            elevation = dp(6).toFloat()
            setOnClickListener { if (playing) onCancel() else onOpen() }
            val gesture = BubbleGesture(slop)
            var down = Point()
            var origin = Point()
            setOnTouchListener { view, event ->
                val x = event.rawX.roundToInt()
                val y = event.rawY.roundToInt()
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        down = Point(x, y)
                        origin = Point(params.x, params.y)
                        gesture.down()
                    }
                    MotionEvent.ACTION_MOVE -> if (gesture.move(x - down.x, y - down.y) == BubbleGesture.Action.DRAG) {
                        params.x = (origin.x + x - down.x).coerceIn(0, limitX)
                        params.y = (origin.y + y - down.y).coerceIn(0, limitY)
                        position = BubblePosition.fromPixels(params.x, params.y, limitX, limitY)
                        wm.updateViewLayout(view, params)
                    }
                    MotionEvent.ACTION_UP -> if (gesture.up() == BubbleGesture.Action.TAP) view.performClick()
                    else -> gesture.up()
                }
                true
            }
        }
    }

    private fun dp(value: Int) = (value * metrics.density).roundToInt()
}
