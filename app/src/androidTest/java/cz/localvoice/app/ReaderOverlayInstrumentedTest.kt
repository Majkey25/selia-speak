package cz.localvoice.app

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Rect
import android.media.AudioManager
import android.os.Build
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Opt in on a disposable, unconfigured emulator with Supertonic installed. Never use a personal device. */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class ReaderOverlayInstrumentedTest {
    @Test fun readsAtATapAndStopsWithoutActivatingTheUnderlyingControl() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("readerOverlayEmulator") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        check(Build.MODEL.startsWith("sdk_gphone") && context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
        val prefs = context.getSharedPreferences(ReaderSettings.PREFERENCES, Context.MODE_PRIVATE)
        val user = context.getSharedPreferences(VoiceAccessibilityService.PREFERENCES, Context.MODE_PRIVATE)
        check(prefs.all.isEmpty() && !user.contains("accessibility_disclosure_version"))
        val services = Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        val resolver = context.contentResolver
        check(Settings.Secure.getString(resolver, services).isNullOrEmpty())
        val pack = LocalVoices.all.single { "cs" in it.languages }
        check(LocalVoices.installed(context, pack))
        val automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val info = automation.serviceInfo
        val flags = info.flags
        val owner = instrumentation.context.packageName
        check(owner != context.packageName)
        val editor = Intent().setClassName(owner, ExternalEditorActivity::class.java.name)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            .putExtra(ExternalEditorActivity.READ_ALOUD_FIXTURE, true)
        val panel = Rect()
        val audio = context.getSystemService(AudioManager::class.java)
        suspend fun verifiedButton(): AccessibilityNodeInfo {
            val label = ExternalEditorActivity.READER_LABEL
            var observed = "no window"
            return checkNotNull(withTimeoutOrNull(30_000) {
                var button: AccessibilityNodeInfo? = null
                while (button == null) {
                    val focused = automation.windows.firstOrNull { it.isFocused }
                    val root = focused?.root
                    observed = "type=${focused?.type} package=${root?.packageName} class=${root?.className}"
                    if (focused?.type == AccessibilityWindowInfo.TYPE_APPLICATION && root?.packageName?.toString() == owner) {
                        button = root.findAccessibilityNodeInfosByText(label).firstOrNull {
                            it.isVisibleToUser && it.isClickable && it.text?.toString() == label
                        }
                        if (button == null) check(root.findAccessibilityNodeInfosByText("Activated").isEmpty()) {
                            "Tap reached the underlying button"
                        }
                    }
                    if (button == null) delay(100)
                }
                button
            }) { "Expected a clickable sentence in $owner, found $observed" }
        }
        suspend fun control(id: Int): AccessibilityNodeInfo = withTimeout(20_000L) {
            Log.i("SeliaSpeakQA", "Waiting for ${context.resources.getResourceEntryName(id)}")
            val label = context.getString(id)
            var found: AccessibilityNodeInfo? = null
            while (found == null) {
                found = automation.windows.asSequence()
                    .filter { it.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
                    .mapNotNull { it.root }.filter { it.packageName?.toString() == context.packageName }
                    .firstNotNullOfOrNull { root ->
                        root.takeIf { it.contentDescription?.toString() == label }
                            ?: root.findAccessibilityNodeInfosByText(label).firstOrNull {
                                it.text?.toString() == label || it.contentDescription?.toString() == label
                            }
                    }
                if (found == null) delay(100)
            }
            found
        }
        try {
            info.flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            automation.serviceInfo = info
            context.startActivity(editor)
            try {
                verifiedButton().getBoundsInScreen(panel)
                check(!panel.isEmpty)
                check(audio.activePlaybackConfigurations.isEmpty())
                UserSettings.acceptAccessibilityDisclosure(context)
                ReaderSettings.save(context, ReaderConfig(enabled = true, packId = pack.id, language = "cs"))
                enableExternalEditorTestService(context, automation).use {
                    for (mode in listOf(R.string.reader_from, R.string.reader_all)) {
                        control(R.string.reader_button)
                        val target = automation.windows.firstOrNull { it.isFocused }
                        check(target?.type == AccessibilityWindowInfo.TYPE_APPLICATION &&
                            target.root?.packageName?.toString() == owner) {
                            "Fixture must have input focus, observed ${target?.type}, ${target?.root?.packageName}"
                        }
                        automation.tap(control(R.string.reader_button))
                        automation.tap(control(mode))
                        if (mode == R.string.reader_from) {
                            control(R.string.reader_pick)
                            automation.tapAt(panel.exactCenterX(), panel.exactCenterY())
                        }
                        control(R.string.reader_stop)
                        withTimeout(60_000L) {
                            while (!ReaderPlayback.busy || audio.activePlaybackConfigurations.isEmpty()) delay(50)
                        }
                        automation.tap(control(R.string.reader_stop))
                        control(R.string.reader_button)
                        withTimeout(20_000L) {
                            while (ReaderPlayback.busy || audio.activePlaybackConfigurations.isNotEmpty()) delay(50)
                        }
                        // Activation would have changed the label in the separate app.
                        verifiedButton()
                        Log.i("SeliaSpeakQA", "Reader stopped over $owner, control intact, mode=${context.resources.getResourceEntryName(mode)}")
                    }
                }
            } finally {
                context.startActivity(Intent(editor).putExtra(ExternalEditorActivity.CLOSE_FIXTURE, true))
            }
        } finally {
            info.flags = flags
            automation.serviceInfo = info
            check(prefs.edit().clear().commit())
            check(user.edit().remove("accessibility_disclosure_version").commit())
            check(Settings.Secure.getString(resolver, services).isNullOrEmpty())
        }
    }

}
