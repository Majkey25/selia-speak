package cz.localvoice.app

import android.app.LocaleManager
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.view.inputmethod.InputMethodManager
import android.view.inputmethod.InputMethodSubtype
import androidx.core.content.edit
import java.util.Locale

data class UserProfile(
    val languageTag: String,
    val style: String,
    val writingSample: String,
    val cleanup: CleanupLevel = CleanupLevel.POLISHED,
    val dictionary: List<DictionaryEntry> = emptyList(),
    val snippets: List<TextSnippet> = emptyList(),
) {
    val locale: Locale get() = Locale.forLanguageTag(languageTag)
}

data class StylePreview(val id: String, val name: String, val example: String)

object UserSettings {
    const val CASUAL = "casual"
    const val BALANCED = "balanced"
    const val PROFESSIONAL = "professional"
    const val CUSTOM = "custom"
    const val VERBATIM = "verbatim"
    const val MAX_WRITING_SAMPLE = 12_000
    const val DEFAULT_LANGUAGE_TAG = "en-US"
    private const val ACCESSIBILITY_DISCLOSURE_VERSION = 1
    private const val THEME = "app_theme"
    private const val MICROPHONE_ICON = "microphone_icon"
    private const val BUBBLE_SIZE = "bubble_size_percent"
    private const val BUBBLE_OPACITY = "bubble_opacity_percent"
    private const val LEGACY_OVERLAY_X = "overlay_x"
    private const val LEGACY_OVERLAY_Y = "overlay_y"
    private const val TEST_MODE = "developer_test_mode"
    private const val MICROPHONE_DENIALS = "microphone_denials"

    internal fun microphoneDenials(context: Context): Int = preferences(context).getInt(MICROPHONE_DENIALS, 0)

    internal fun saveMicrophoneDenials(context: Context, count: Int) {
        preferences(context).edit().putInt(MICROPHONE_DENIALS, count).apply()
    }
    private val styles = setOf(CASUAL, BALANCED, PROFESSIONAL, CUSTOM, VERBATIM)
    private val supportedLanguageTags = listOf("en-US", "cs-CZ", "de-DE", "fr-FR", "es-ES")
    private val supportedLanguages = supportedLanguageTags.map { Locale.forLanguageTag(it).language }.toSet()

    fun load(context: Context, requestedLanguageTag: String? = null): UserProfile {
        val preferences = preferences(context)
        val savedLanguageTag = preferences.getString("language_tag", null)
        if (requestedLanguageTag == null && savedLanguageTag != null) {
            migrateLegacyProfile(preferences, savedLanguageTag)
        }
        val languageTag = requestedLanguageTag
            ?.takeIf { Locale.forLanguageTag(it).language.isNotBlank() }
            ?: savedLanguageTag
            ?.takeIf { Locale.forLanguageTag(it).language.isNotBlank() }
            ?: DEFAULT_LANGUAGE_TAG
        val suffix = profileSuffix(languageTag)
        val useLegacyProfile = requestedLanguageTag == null ||
            profileSuffix(savedLanguageTag.orEmpty()) == suffix
        val sample = (preferences.getString("writing_sample_$suffix", null)
            ?: preferences.getString("writing_sample", "").takeIf { useLegacyProfile })
            .orEmpty().take(MAX_WRITING_SAMPLE)
        val savedStyle = (preferences.getString("style_$suffix", null)
            ?: preferences.getString("style", BALANCED).takeIf { useLegacyProfile }
            ?: BALANCED).orEmpty()
        val style = savedStyle.takeIf { it in styles && (it != CUSTOM || sample.isNotBlank()) } ?: BALANCED
        val cleanup = runCatching {
            CleanupLevel.valueOf(preferences.getString("cleanup_$suffix", CleanupLevel.POLISHED.name).orEmpty())
        }.getOrDefault(CleanupLevel.POLISHED)
        return UserProfile(
            languageTag = languageTag,
            style = style,
            writingSample = sample,
            cleanup = cleanup,
            dictionary = Personalization.decodeDictionary(
                preferences.getString("dictionary_$suffix", "[]").orEmpty(),
            ),
            snippets = Personalization.decodeSnippets(
                preferences.getString("snippets_$suffix", "[]").orEmpty(),
            ),
        )
    }

    fun save(context: Context, profile: UserProfile, onboardingDone: Boolean = true) {
        val languageTag = Locale.forLanguageTag(profile.languageTag).toLanguageTag()
        require(Locale.forLanguageTag(languageTag).language.isNotBlank()) { "Invalid language" }
        val sample = profile.writingSample.trim().take(MAX_WRITING_SAMPLE)
        val style = profile.style.takeIf { it in styles && (it != CUSTOM || sample.isNotBlank()) } ?: BALANCED
        val suffix = profileSuffix(languageTag)
        preferences(context).edit {
            putString("language_tag", languageTag)
            putString("style_$suffix", style)
            putString("writing_sample_$suffix", sample)
            putString("cleanup_$suffix", profile.cleanup.name)
            putString("dictionary_$suffix", Personalization.encodeDictionary(profile.dictionary))
            putString("snippets_$suffix", Personalization.encodeSnippets(profile.snippets))
            putBoolean("onboarding_done", onboardingDone)
        }
    }

    fun isOnboardingDone(context: Context): Boolean = preferences(context)
        .getBoolean("onboarding_done", false)

    internal fun testModeEnabled(context: Context): Boolean = preferences(context).getBoolean(TEST_MODE, false)

    internal fun setTestMode(context: Context, enabled: Boolean) {
        preferences(context).edit { putBoolean(TEST_MODE, enabled) }
    }

    internal fun observeTestMode(context: Context, onChange: (Boolean) -> Unit): AutoCloseable {
        val saved = preferences(context)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == TEST_MODE) onChange(saved.getBoolean(TEST_MODE, false))
        }
        saved.registerOnSharedPreferenceChangeListener(listener)
        onChange(saved.getBoolean(TEST_MODE, false))
        return AutoCloseable { saved.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    fun accessibilityDisclosureAccepted(context: Context): Boolean = preferences(context)
        .getInt("accessibility_disclosure_version", 0) >= ACCESSIBILITY_DISCLOSURE_VERSION

    fun acceptAccessibilityDisclosure(context: Context) {
        preferences(context).edit {
            putInt("accessibility_disclosure_version", ACCESSIBILITY_DISCLOSURE_VERSION)
        }
    }

    internal fun appearance(context: Context): AppearancePreferences {
        val saved = preferences(context)
        val theme = saved.getString(THEME, null)
        val icon = saved.getString(MICROPHONE_ICON, null)
        return AppearancePreferences(
            theme = AppThemeMode.entries.find { it.name == theme } ?: AppThemeMode.SYSTEM,
            microphoneIcon = MicrophoneIcon.entries.find { it.name == icon } ?: MicrophoneIcon.MICROPHONE,
            bubble = readBubble(saved),
        )
    }

    internal fun saveAppearance(context: Context, value: AppearancePreferences) {
        preferences(context).edit {
            putString(THEME, value.theme.name)
            putString(MICROPHONE_ICON, value.microphoneIcon.name)
            putBubble(value.bubble)
        }
    }

    fun bubble(context: Context): BubblePreferences = readBubble(preferences(context))

    private fun readBubble(saved: SharedPreferences): BubblePreferences {
        val defaults = BubblePreferences()
        return BubblePreferences.from(
            sizePercent = saved.getInt(BUBBLE_SIZE, defaults.sizePercent),
            opacityPercent = saved.getInt(BUBBLE_OPACITY, defaults.opacityPercent),
        )
    }

    fun saveBubble(context: Context, value: BubblePreferences) {
        preferences(context).edit { putBubble(value) }
    }

    internal fun bubblePosition(context: Context, orientation: BubbleOrientation): BubblePosition? {
        val saved = preferences(context)
        val horizontal = saved.getFloat(orientation.positionKey("x"), Float.NaN)
        val vertical = saved.getFloat(orientation.positionKey("y"), Float.NaN)
        if (horizontal in 0f..1f && vertical in 0f..1f) return BubblePosition(horizontal, vertical)
        if (!saved.contains(LEGACY_OVERLAY_X) || !saved.contains(LEGACY_OVERLAY_Y)) return null
        val metrics = context.resources.displayMetrics
        val size = readBubble(saved).diameterPx(metrics.density)
        val shortSide = minOf(metrics.widthPixels, metrics.heightPixels)
        val longSide = maxOf(metrics.widthPixels, metrics.heightPixels)
        val portrait = orientation == BubbleOrientation.PORTRAIT
        return BubblePosition.fromPixels(
            saved.getInt(LEGACY_OVERLAY_X, 0), saved.getInt(LEGACY_OVERLAY_Y, 0),
            (if (portrait) shortSide else longSide) - size,
            (if (portrait) longSide else shortSide) - size,
        )
    }

    internal fun saveBubblePosition(context: Context, orientation: BubbleOrientation, position: BubblePosition) {
        preferences(context).edit {
            putFloat(orientation.positionKey("x"), position.horizontal)
            putFloat(orientation.positionKey("y"), position.vertical)
        }
    }

    internal fun resetBubblePositions(context: Context) {
        preferences(context).edit {
            BubbleOrientation.entries.forEach {
                remove(it.positionKey("x"))
                remove(it.positionKey("y"))
            }
            remove(LEGACY_OVERLAY_X)
            remove(LEGACY_OVERLAY_Y)
        }
    }

    internal fun observeMicrophoneAppearance(context: Context, onChange: () -> Unit): AutoCloseable {
        val saved = preferences(context)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == BUBBLE_SIZE || key == BUBBLE_OPACITY || key.startsWith("overlay_")) onChange()
        }
        saved.registerOnSharedPreferenceChangeListener(listener)
        onChange()
        return AutoCloseable { saved.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    private fun BubbleOrientation.positionKey(axis: String) = "overlay_${name.lowercase(Locale.ROOT)}_$axis"

    private fun SharedPreferences.Editor.putBubble(value: BubblePreferences) {
        val safe = BubblePreferences.from(value.sizePercent, value.opacityPercent)
        putInt(BUBBLE_SIZE, safe.sizePercent)
        putInt(BUBBLE_OPACITY, safe.opacityPercent)
    }

    fun availableLanguages(context: Context): List<Locale> {
        val localeList = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.getSystemService(LocaleManager::class.java).systemLocales
        } else {
            context.resources.configuration.locales
        }
        val systemTags = (0 until localeList.size())
            .map(localeList::get)
            .map(Locale::toLanguageTag)
        val inputManager = context.getSystemService(InputMethodManager::class.java)
        val keyboardTags = inputManager.enabledInputMethodList.flatMap { inputMethod ->
            inputManager.getEnabledInputMethodSubtypeList(inputMethod, true).map { subtype ->
                subtype.localeTag()
            }
        }
        return availableLanguageTags(systemTags, keyboardTags).map(Locale::forLanguageTag)
    }

    internal fun availableLanguageTags(systemTags: List<String>, keyboardTags: List<String>): List<String> {
        val preferred = mergeLanguageTags(systemTags, keyboardTags)
            .filter { Locale.forLanguageTag(it).language in supportedLanguages }
            .distinctBy { Locale.forLanguageTag(it).language }
        val preferredLanguages = preferred.map { Locale.forLanguageTag(it).language }.toSet()
        return preferred + supportedLanguageTags.filter {
            Locale.forLanguageTag(it).language !in preferredLanguages
        }
    }

    internal fun mergeLanguageTags(systemTags: List<String>, keyboardTags: List<String>): List<String> =
        (systemTags + keyboardTags)
            .asSequence()
            .map { it.replace('_', '-') }
            .map(Locale::forLanguageTag)
            .filter { it.language.isNotBlank() }
            .map(Locale::toLanguageTag)
            .distinct()
            .toList()

    fun styleName(style: String): String = when (style) {
        CASUAL -> "Natural"
        PROFESSIONAL -> "Professional"
        CUSTOM -> "My style"
        VERBATIM -> "Verbatim"
        else -> "Balanced"
    }

    fun stylePreviews(language: String): List<StylePreview> {
        val examples = when (language) {
            "cs" -> listOf(
                "Ahoj, dneska to asi nestihnu, ozvu se večer.",
                "Dnes to pravděpodobně nestihnu. Ozvu se večer.",
                "Dnes bohužel termín nestihnu. Aktualizaci vám pošlu večer.",
            )
            "de" -> listOf(
                "Hi, ich schaffe es heute wohl nicht, ich melde mich heute Abend.",
                "Ich schaffe es heute wahrscheinlich nicht. Ich melde mich heute Abend.",
                "Leider kann ich den Termin heute nicht einhalten. Am Abend sende ich Ihnen ein Update.",
            )
            "fr" -> listOf(
                "Salut, je n’y arriverai sans doute pas aujourd’hui, je te réponds ce soir.",
                "Je n’y arriverai probablement pas aujourd’hui. Je répondrai ce soir.",
                "Je ne pourrai malheureusement pas respecter le délai aujourd’hui. Je vous enverrai un point ce soir.",
            )
            "es" -> listOf(
                "Hola, creo que hoy no llego, te escribo esta noche.",
                "Probablemente no llegue hoy. Escribiré esta noche.",
                "Lamentablemente, hoy no podré cumplir el plazo. Le enviaré una actualización esta noche.",
            )
            else -> listOf(
                "Hey, I probably won’t make it today, I’ll message you tonight.",
                "I probably won’t make it today. I’ll send an update tonight.",
                "Unfortunately, I will not meet today’s deadline. I will send you an update this evening.",
            )
        }
        return listOf(
            StylePreview(CASUAL, "Natural", examples[0]),
            StylePreview(BALANCED, "Balanced", examples[1]),
            StylePreview(PROFESSIONAL, "Professional", examples[2]),
        )
    }

    private fun preferences(context: Context) = context.getSharedPreferences(
        VoiceAccessibilityService.PREFERENCES,
        Context.MODE_PRIVATE,
    )

    private fun migrateLegacyProfile(preferences: SharedPreferences, languageTag: String) {
        val suffix = profileSuffix(languageTag)
        preferences.edit {
            if (!preferences.contains("style_$suffix")) {
                preferences.getString("style", null)?.let { putString("style_$suffix", it) }
            }
            if (!preferences.contains("writing_sample_$suffix")) {
                preferences.getString("writing_sample", null)?.let { putString("writing_sample_$suffix", it) }
            }
        }
    }

    private fun profileSuffix(languageTag: String): String = Locale.forLanguageTag(languageTag)
        .toLanguageTag()
        .lowercase(Locale.ROOT)

    @Suppress("DEPRECATION")
    private fun InputMethodSubtype.localeTag(): String = languageTag.ifBlank { locale }
}
