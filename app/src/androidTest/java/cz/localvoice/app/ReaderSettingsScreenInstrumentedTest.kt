package cz.localvoice.app

import androidx.activity.ComponentActivity
import androidx.lifecycle.ViewModelProvider
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.Locale
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReaderSettingsScreenInstrumentedTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val transfers = ReaderTransfers()

    @Test fun recreatingTheReaderKeepsItsTransferAndRunsItOnlyOnce() {
        val finish = CompletableDeferred<Unit>()
        var starts = 0
        val active = ui.runOnIdle {
            ViewModelProvider(ui.activity)[ReaderTransfers::class.java].also { owner ->
                owner.start("sample") { starts++; finish.await() }
            }
        }
        ui.activityRule.scenario.recreate()
        ui.runOnIdle {
            val restored = ViewModelProvider(ui.activity)[ReaderTransfers::class.java]
            assertEquals(active, restored)
            assertEquals(true, restored.busy)
            restored.start("other") { starts++ }
            assertEquals("sample", restored.packId)
            finish.complete(Unit)
        }
        ui.waitUntil(5_000) { !active.busy }
        assertEquals(1, starts)
        assertEquals(1, active.revision)
        assertEquals(null, active.failure)
    }

    @Test fun enablingNeedsAUsableVoiceAndExplicitAgreementButTurningOffAlwaysWorks() {
        var usable by mutableStateOf(false)
        var enabled by mutableStateOf(false)
        var accessRequests = 0
        ui.setContent {
            SpeakTheme {
                Column { ReaderSwitch(enabled, usable, false, { accessRequests++ }) { enabled = it } }
            }
        }
        fun node(id: Int) = ui.onNodeWithText(ui.activity.getString(id))
        val toggle = node(R.string.reader_settings_switch)
        toggle.assertIsOff().assertIsNotEnabled()
        ui.runOnIdle { usable = true }
        toggle.assertIsEnabled().performClick()
        node(R.string.reader_settings_consent_access).assertExists()
        node(R.string.reader_settings_consent_bounds).assertExists()
        node(R.string.reader_settings_consent_privacy).assertExists()
        node(R.string.reader_settings_consent_voice).assertExists()
        node(R.string.cancel).performClick()
        toggle.assertIsOff()
        node(R.string.reader_settings_access).assertDoesNotExist()
        toggle.performClick()
        node(R.string.reader_settings_agree).performClick()
        toggle.assertIsOn()
        ui.runOnIdle { assertEquals(0, accessRequests) }
        node(R.string.reader_settings_access).performClick()
        ui.runOnIdle {
            assertEquals(1, accessRequests)
            usable = false
        }
        toggle.assertIsEnabled().performClick().assertIsOff().assertIsNotEnabled()
        node(R.string.reader_settings_access).assertDoesNotExist()
    }

    @Test fun changingFromAnEnabledPackRequiresConfirmationBeforeHandingTextToAndroid() {
        val voice = ReaderVoice("test-voice", "Test voice", "cs-CZ")
        var selected by mutableStateOf<ReaderVoice?>(null)
        var downloading by mutableStateOf(true)
        ui.setContent {
            SpeakTheme {
                Column { ReaderAndroidVoices(listOf(voice), selected, needsConsent = true, enabled = !downloading) { selected = it } }
            }
        }
        val choice = ui.onNodeWithText(voice.name, substring = true)
        choice.assertIsNotEnabled()
        ui.runOnIdle { downloading = false }
        choice.assertIsEnabled()
        choice.performClick()
        ui.onNodeWithText(ui.activity.getString(R.string.reader_settings_engine_consent, voice.name)).assertExists()
        ui.onNodeWithText(ui.activity.getString(R.string.cancel)).performClick()
        ui.runOnIdle { assertEquals(null, selected) }
        choice.performClick()
        ui.onNodeWithText(ui.activity.getString(R.string.reader_settings_use_android)).performClick()
        ui.runOnIdle { assertEquals(voice, selected) }
    }

    @Test fun languageSearchDoesNotSelectAResultUntilTapped() {
        val choices = readerLanguages(listOf("en", "cs"), Locale.ENGLISH)
        var current by mutableStateOf(choices.single { it.code == "en" })
        ui.setContent {
            SpeakTheme {
                ReaderLanguageFilter(choices, current, true) { code -> current = choices.single { it.code == code } }
            }
        }
        ui.onNodeWithText(ui.activity.getString(R.string.reader_settings_language, current.name)).performClick()
        ui.onNode(hasSetTextAction()).performTextReplacement("cestina")
        ui.runOnIdle { assertEquals("en", current.code) }
        ui.onNodeWithText("Czech").performClick()
        ui.runOnIdle { assertEquals("cs", current.code) }
    }

    @Test fun pocketShowsTheActionForEachStateAndProtectsSharedModels() {
        val pack = checkNotNull(PocketCatalog.forLanguage("cs"))
        var state by mutableStateOf(ReaderPackState.AVAILABLE)
        var shared by mutableStateOf(false)
        var idle by mutableStateOf(true)
        var config by mutableStateOf(ReaderConfig())
        ui.setContent {
            SpeakTheme {
                ReaderPackCard(pack, state, idle, pack.languages, config, requiredByProfile = shared,
                    transfers = transfers,
                    onSelect = { tag, index -> config = config.copy(language = tag, speaker = index, packId = pack.id) },
                    onStart = { error("Unexpected download or removal") }, onFinish = {})
            }
        }
        fun action(id: Int) = ui.onNodeWithContentDescription(
            ui.activity.getString(R.string.action_for_subject, ui.activity.getString(id), pack.name))
        action(R.string.pocket_download).assertExists()
        ui.runOnIdle { state = ReaderPackState.PARTIAL }
        action(R.string.pocket_resume).assertExists()
        ui.runOnIdle {
            state = ReaderPackState.INSTALLED
            shared = true
            idle = false
        }
        ui.onNodeWithText(pack.speakers.single()).assertIsNotEnabled()
        ui.runOnIdle { idle = true }
        action(R.string.remove_model).assertDoesNotExist()
        ui.onNodeWithText(ui.activity.getString(R.string.pocket_in_use)).assertExists()
        ui.onNodeWithText(pack.speakers.single()).performClick()
        ui.runOnIdle {
            assertEquals(ReaderConfig(language = "cs", packId = pack.id), config)
            shared = false
        }
        action(R.string.remove_model).assertExists()
    }

    @Test fun choosingADialectAndSpeakerAndCancellingRemovalKeepsTheVoice() {
        val pack = LocalVoicePack("test", "Sample pack", listOf("en-US", "en-GB"), 100_000, "Test license",
            "https://example.test/license", "https://example.test/source", listOf("First", "Second"))
        var config by mutableStateOf(ReaderConfig())
        var state by mutableStateOf(ReaderPackState.PARTIAL)
        ui.setContent {
            SpeakTheme {
                ReaderPackCard(pack, state, true, pack.languages, config, requiredByProfile = false,
                    transfers = transfers,
                    onSelect = { tag, index -> config = ReaderConfig(language = tag, speaker = index, packId = pack.id) },
                    onStart = { error("Unexpected download or removal") }, onFinish = {})
            }
        }
        fun action(id: Int) = ui.onNodeWithContentDescription(
            ui.activity.getString(R.string.action_for_subject, ui.activity.getString(id), pack.name))
        action(R.string.resume_download).assertExists()
        action(R.string.discard_download).performClick()
        ui.onNodeWithText(ui.activity.getString(R.string.cancel)).performClick()
        ui.runOnIdle { state = ReaderPackState.INSTALLED }
        ui.onNodeWithText(readerLanguageName("en-GB", ui.activity.resources.configuration.locales[0])).performClick()
        action(R.string.reader_settings_speaker).performClick()
        ui.onNodeWithText("Second").performClick()
        action(R.string.remove_model).performClick()
        ui.onNodeWithText(ui.activity.getString(R.string.reader_settings_remove_current)).assertExists()
        ui.onNodeWithText(ui.activity.getString(R.string.cancel)).performClick()
        ui.runOnIdle { assertEquals(ReaderConfig(language = "en-GB", speaker = 1, packId = pack.id), config) }
    }
}
