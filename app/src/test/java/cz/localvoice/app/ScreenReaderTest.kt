package cz.localvoice.app

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.view.MotionEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.Button
import androidx.core.view.descendants
import android.view.ViewGroup
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowWindowManagerImpl

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class ScreenReaderTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val selected = ReaderConfig(enabled = true, language = "cs-CZ", nativeVoice = "fixture")

    @Test fun delayedLocalSelectionKeepsInterveningConsentAndSpeedChanges() {
        ReaderSettings.save(context, selected)
        val starting = ReaderSettings.load(context)
        ReaderSettings.save(context, selected.copy(enabled = false, speed = 1.5f))
        val result = ReaderSettings.selectLocal(context, starting, "pocket", "en", 1)
        assertEquals(ReaderConfig(language = "en", packId = "pocket", speaker = 1, speed = 1.5f), result)
        assertEquals(result, ReaderSettings.load(context))
    }

    @Test fun delayedLocalSelectionCannotReplaceAnotherWindowsVoiceOrRestoreAClearedChoice() {
        val starting = selected.copy(nativeVoice = null, packId = "pocket", speaker = 1)
        for (replacement in listOf(starting.copy(speaker = 2), selected, ReaderConfig())) {
            ReaderSettings.save(context, starting)
            val pending = ReaderSettings.load(context)
            ReaderSettings.save(context, replacement)
            assertEquals(replacement, ReaderSettings.selectLocal(context, pending, "import", "cs", 0))
            assertEquals(replacement, ReaderSettings.load(context))
        }
    }

    @Test fun missingOrAmbiguousVoicesCannotEnableReading() {
        assertFalse(ReaderSettings.load(context).enabled)
        for (invalid in listOf(ReaderConfig(enabled = true), selected.copy(language = ""),
            selected.copy(packId = "pack"), selected.copy(nativeVoice = null), selected.copy(speaker = -1))) {
            ReaderSettings.save(context, invalid)
            assertFalse(ReaderSettings.load(context).enabled)
        }
        val pack = selected.copy(nativeVoice = null, packId = "fixture", speaker = 2, speed = 1.25f)
        ReaderSettings.save(context, pack)
        assertEquals(pack, ReaderSettings.load(context))
        ReaderSettings.save(context, selected)
        assertEquals(selected, ReaderSettings.load(context))
    }

    @Test fun openingRequiresBothGrantsAndLeavingTheAppOrDisablingClosesSelection() {
        // Robolectric 28 does not grant AndroidX's own signature permission on installation.
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(
            "${context.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
        )
        val controller = Robolectric.buildService(VoiceAccessibilityService::class.java).create()
        val service = controller.get()
        val wm = Shadow.extract<ShadowWindowManagerImpl>(service.getSystemService(Context.WINDOW_SERVICE))
        val window = AccessibilityWindowInfo.obtain()
        shadowOf(window).setType(AccessibilityWindowInfo.TYPE_APPLICATION)
        shadowOf(window).setFocused(true)
        shadowOf(service).setWindows(listOf(window))
        fun idle() = shadowOf(Looper.getMainLooper()).idle()
        fun button(id: Int) = (wm.views.single() as ViewGroup).descendants.filterIsInstance<Button>()
            .single { it.text == context.getString(id) }
        fun openPicker() {
            assertEquals(context.getString(R.string.reader_button), wm.views.single().contentDescription)
            wm.views.single().performClick()
            button(R.string.reader_from).performClick()
            button(R.string.reader_move_up).performClick()
            button(R.string.reader_move_down).performClick()
            assertTrue(button(R.string.reader_cancel).isEnabled)
        }
        try {
            ReaderSettings.save(context, selected)
            AccessibilityService::class.java.getDeclaredMethod("onServiceConnected")
                .apply { isAccessible = true }.invoke(service)
            idle()
            assertTrue(wm.views.isEmpty())
            UserSettings.acceptAccessibilityDisclosure(context)
            idle()
            openPicker()
            ServiceConnection.updateAppVisible(true)
            idle()
            assertTrue(wm.views.isEmpty())
            ServiceConnection.updateAppVisible(false)
            idle()
            openPicker()
            shadowOf(service).setWindows(emptyList())
            service.onAccessibilityEvent(AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOWS_CHANGED))
            idle()
            shadowOf(service).setWindows(listOf(window))
            openPicker()
            context.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
            idle()
            assertTrue(wm.views.isEmpty())
            context.sendBroadcast(Intent(Intent.ACTION_USER_PRESENT))
            idle()
            openPicker()
            ReaderSettings.save(context, selected.copy(enabled = false))
            idle()
            assertTrue(wm.views.isEmpty())
            ReaderSettings.save(context, selected)
            idle()
            openPicker()
        } finally {
            ServiceConnection.updateAppVisible(false)
            controller.destroy()
            idle()
        }
        assertTrue(wm.views.isEmpty())
    }

    @Test fun selectingConsumesTapsButDoesNotReadOnDragOrCancelledTouch() {
        val points = mutableListOf<android.graphics.Point>()
        val wm = Shadow.extract<ShadowWindowManagerImpl>(context.getSystemService(Context.WINDOW_SERVICE))
        val overlay = ReaderOverlay(context, {}, {}, {}, { points += it }, {})
        try {
            assertTrue(overlay.show(ReaderOverlay.Mode.PICK))
            val content = wm.views.single()
            fun dispatch(action: Int, x: Float) {
                val event = MotionEvent.obtain(0, 0, action, x, 98f, 0)
                assertTrue(content.dispatchTouchEvent(event))
                event.recycle()
            }
            dispatch(MotionEvent.ACTION_DOWN, 43f)
            dispatch(MotionEvent.ACTION_CANCEL, 43f)
            dispatch(MotionEvent.ACTION_DOWN, 43f)
            dispatch(MotionEvent.ACTION_MOVE, 220f)
            dispatch(MotionEvent.ACTION_UP, 43f)
            assertTrue(points.isEmpty())
            dispatch(MotionEvent.ACTION_DOWN, 43f)
            dispatch(MotionEvent.ACTION_UP, 43f)
            assertEquals(listOf(android.graphics.Point(43, 98)), points)
        } finally {
            overlay.show(ReaderOverlay.Mode.HIDDEN)
        }
    }
}
