package cz.localvoice.app

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.LooperMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.shadows.ShadowClipboardManager
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class ClipboardFallbackTest {
    @Implements(ClipboardManager::class)
    class RestrictedClipboard : ShadowClipboardManager() {
        var deny = false

        @Implementation override fun setPrimaryClip(clip: ClipData) {
            if (deny) throw SecurityException("Clipboard unavailable")
            super.setPrimaryClip(clip)
        }
    }

    @Test
    @Config(shadows = [RestrictedClipboard::class])
    fun aRefusedCopyKeepsBothChoicesAvailableUntilRetryOrExpiry() {
        val controller = Robolectric.buildService(VoiceAccessibilityService::class.java).create()
        val service = controller.get()
        val clipboard = service.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val restrictions = Shadow.extract<RestrictedClipboard>(clipboard)
        val looper = shadowOf(Looper.getMainLooper())
        try {
            clipboard.setPrimaryClip(ClipData.newPlainText("existing", "untouched"))
            service.offerCopy("edited", "uncorrected")
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            val outside = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, -100f, -100f, 0)
            try {
                dialog.dispatchTouchEvent(outside)
            } finally {
                outside.recycle()
            }
            assertTrue(dialog.isShowing)
            restrictions.deny = true
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).performClick()
            looper.idle()
            assertTrue(dialog.isShowing)
            assertEquals("untouched", clipboard.primaryClip?.getItemAt(0)?.text)
            assertEquals(service.getString(R.string.copy_failed), ShadowToast.getTextOfLatestToast())
            restrictions.deny = false
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            looper.idle()
            assertFalse(dialog.isShowing)
            assertEquals("edited", clipboard.primaryClip?.getItemAt(0)?.text)

            service.offerCopy("private")
            val limited = ShadowAlertDialog.getLatestAlertDialog()
            looper.idleFor(Duration.ofSeconds(55))
            restrictions.deny = true
            limited.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            looper.idle()
            assertTrue(limited.isShowing)
            looper.idleFor(Duration.ofSeconds(5))
            assertFalse(limited.isShowing)
            assertEquals("edited", clipboard.primaryClip?.getItemAt(0)?.text)
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun fallbackKeepsClipboardPrivateUntilExplicitCopyAndMarksItSensitive() {
        val controller = Robolectric.buildService(VoiceAccessibilityService::class.java).create()
        val service = controller.get()
        val clipboard = service.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("existing", "keep me"))
        try {
            service.offerCopy("private transcript")
            assertEquals("keep me", clipboard.primaryClip?.getItemAt(0)?.text)
            ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("keep me", clipboard.primaryClip?.getItemAt(0)?.text)

            service.offerCopy("approved transcript")
            ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("approved transcript", clipboard.primaryClip?.getItemAt(0)?.text)
            assertTrue(clipboard.primaryClip?.description?.extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true)
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun fallbackLetsTheUserCopyEitherEditedOrOriginalText() {
        val controller = Robolectric.buildService(VoiceAccessibilityService::class.java).create()
        val service = controller.get()
        val clipboard = service.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val original = "First sentence.\nSecond sentence."
        val edited = "First sentence."
        val looper = shadowOf(Looper.getMainLooper())
        clipboard.setPrimaryClip(ClipData.newPlainText("existing", "keep me"))
        try {
            service.offerCopy(edited, original)
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            val copyOriginal = dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
            assertEquals(service.getString(R.string.copy_original_transcript), copyOriginal?.text?.toString())
            assertEquals("keep me", clipboard.primaryClip?.getItemAt(0)?.text)
            copyOriginal.performClick()
            looper.idle()
            assertEquals(original, clipboard.primaryClip?.getItemAt(0)?.text)
            assertTrue(clipboard.primaryClip?.description?.extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true)

            service.offerCopy(edited, original)
            val copyEdited = ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE)
            assertEquals(service.getString(R.string.copy_edited_result), copyEdited.text.toString())
            copyEdited.performClick()
            looper.idle()
            assertEquals(edited, clipboard.primaryClip?.getItemAt(0)?.text)
            assertTrue(clipboard.primaryClip?.description?.extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true)

            service.offerCopy(edited, edited)
            val same = ShadowAlertDialog.getLatestAlertDialog()
            assertEquals(View.GONE, same.getButton(AlertDialog.BUTTON_NEUTRAL).visibility)
            assertEquals(service.getString(R.string.copy_result), same.getButton(AlertDialog.BUTTON_POSITIVE).text.toString())
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun pendingCopyExpiresAndIsDismissedOnFeedbackInterruptOrUnbind() {
        val controller = Robolectric.buildService(VoiceAccessibilityService::class.java).create()
        val service = controller.get()
        val clipboard = service.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("existing", "keep me"))
        try {
            service.offerCopy("private transcript")
            val expired = ShadowAlertDialog.getLatestAlertDialog()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(1))
            assertFalse(expired.isShowing)
            expired.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("keep me", clipboard.primaryClip?.getItemAt(0)?.text)

            service.offerCopy("another transcript")
            val interrupted = ShadowAlertDialog.getLatestAlertDialog()
            ServiceConnection.update(true)
            service.onInterrupt()
            assertFalse(interrupted.isShowing)
            assertEquals("keep me", clipboard.primaryClip?.getItemAt(0)?.text)
            assertTrue(ServiceConnection.connected.value)

            service.offerCopy("transcript before unbind")
            val beforeUnbind = ShadowAlertDialog.getLatestAlertDialog()
            assertTrue(beforeUnbind.isShowing)
            service.onUnbind(null)
            assertFalse(beforeUnbind.isShowing)
            assertEquals("keep me", clipboard.primaryClip?.getItemAt(0)?.text)
            assertFalse(ServiceConnection.connected.value)
        } finally {
            controller.destroy()
        }
    }
}
