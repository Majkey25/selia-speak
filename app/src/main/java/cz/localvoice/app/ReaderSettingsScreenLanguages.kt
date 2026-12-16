package cz.localvoice.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.text.Collator
import java.util.Locale

internal fun readerLanguageName(tag: String, locale: Locale): String =
    Locale.forLanguageTag(tag).getDisplayName(locale).ifBlank { tag }.replaceFirstChar { it.titlecase(locale) }

// Audio samples follow the voice locale, independently of the app language. Never use text from the screen.
internal fun readerSample(tag: String): String {
    val locale = Locale.forLanguageTag(tag)
    return when (locale.language) {
        "ar" -> "مرحبًا. هكذا يبدو صوتي عندما أقرأ بصوت عالٍ."
        "bg" -> "Здравейте. Така звучи гласът ми, когато чета на глас."
        "cs" -> "Dobrý den. Takto zní můj hlas při čtení textu."
        "da" -> "Hej. Sådan lyder min stemme, når jeg læser højt."
        "de" -> "Guten Tag. So klingt meine Stimme beim Vorlesen."
        "el" -> "Καλημέρα. Έτσι ακούγεται η φωνή μου όταν διαβάζω δυνατά."
        "en" -> "Hello. This is how my voice sounds when I read aloud."
        "es" -> "Hola. Así suena mi voz cuando leo en voz alta."
        "et" -> "Tere. Nii kõlab mu hääl, kui ma ette loen."
        "fi" -> "Hei. Tältä ääneni kuulostaa, kun luen ääneen."
        "fr" -> "Bonjour. Voici ma voix quand je lis à haute voix."
        "hi" -> "नमस्ते। पाठ पढ़ते समय मेरी आवाज़ ऐसी सुनाई देती है।"
        "hr" -> "Dobar dan. Ovako zvuči moj glas dok čitam naglas."
        "hu" -> "Jó napot! Így hangzik a hangom felolvasás közben."
        "id", "in" -> "Halo. Beginilah suara saya saat membaca teks."
        "it" -> "Buongiorno. Ecco la mia voce quando leggo ad alta voce."
        "ja" -> "こんにちは。文章を読み上げるときの私の声です。"
        "ko" -> "안녕하세요. 제가 글을 읽을 때는 이런 목소리가 납니다."
        "lt" -> "Sveiki. Taip skamba mano balsas, kai skaitau garsiai."
        "lv" -> "Labdien! Tā skan mana balss, kad lasu skaļi."
        "nl" -> "Hallo. Zo klinkt mijn stem als ik voorlees."
        "pl" -> "Dzień dobry. Tak brzmi mój głos, gdy czytam na głos."
        "pt" -> "Olá. É assim que soa a minha voz quando leio em voz alta."
        "ro" -> "Bună ziua. Așa sună vocea mea când citesc cu voce tare."
        "ru" -> "Здравствуйте. Так звучит мой голос, когда я читаю вслух."
        "sk" -> "Dobrý deň. Takto znie môj hlas pri čítaní textu."
        "sl" -> "Dober dan. Tako zveni moj glas, ko berem na glas."
        "sv" -> "Hej. Så här låter min röst när jag läser högt."
        "tr" -> "Merhaba. Sesli okurken sesim böyle duyuluyor."
        "uk" -> "Добрий день. Так звучить мій голос, коли я читаю вголос."
        "vi" -> "Xin chào. Đây là giọng của tôi khi đọc văn bản."
        "zh" -> "你好，这是我朗读时的声音。"
        else -> readerLanguageName(tag, locale)
    }
}

internal data class ReaderLanguage(val code: String, val name: String, val nativeName: String, val aliases: String) {
    fun matches(query: String): Boolean = aliases.contains(query.searchKey())
}

// Keep regional variants together for browsing. Playback always uses the exact tag of the chosen voice.
internal fun readerLanguages(tags: Collection<String>, locale: Locale): List<ReaderLanguage> {
    val collator = Collator.getInstance(locale)
    return tags.distinct().map(Locale::forLanguageTag).filter { it.language.isNotBlank() }
        .groupBy { it.language }.map { (code, variants) ->
            val language = Locale.forLanguageTag(code)
            val aliases = (variants + language).distinct().joinToString("\n") { it.languageAliases(locale) }
            ReaderLanguage(code, readerLanguageName(code, locale), readerLanguageName(code, language), aliases.searchKey())
        }.sortedWith { a, b -> collator.compare(a.name, b.name) }
}

@Composable
internal fun ReaderLanguageFilter(
    choices: List<ReaderLanguage>, current: ReaderLanguage, enabled: Boolean, onFilter: (String) -> Unit,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    OutlinedButton(onClick = { open = true }, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
        Icon(painterResource(R.drawable.ic_language), null, Modifier.size(18.dp))
        Text(stringResource(R.string.reader_settings_language, current.name), Modifier.padding(start = 8.dp))
    }
    if (!open) return
    var query by rememberSaveable { mutableStateOf("") }
    val results = remember(choices, query) { choices.filter { it.matches(query) } }
    val scroll = key(query) { rememberLazyListState() }
    AlertDialog(
        onDismissRequest = { open = false }, modifier = Modifier.dialogEntrance(),
        title = { Text(stringResource(R.string.catalog_choose_languages)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(query, { query = it.take(80) }, Modifier.fillMaxWidth(), singleLine = true,
                    leadingIcon = { Icon(painterResource(R.drawable.ic_search), null, Modifier.size(18.dp)) },
                    label = { Text(stringResource(R.string.search_languages)) })
                LazyColumn(Modifier.heightIn(max = 320.dp), state = scroll) {
                    if (results.isEmpty()) item { Text(stringResource(R.string.reader_settings_no_languages)) }
                    items(results, key = { it.code }) { language ->
                        val active = language.code == current.code
                        TextButton(onClick = {
                            onFilter(language.code)
                            open = false
                        }, modifier = Modifier.fillMaxWidth().semantics { selected = active }) {
                            Column(Modifier.weight(1f)) {
                                Text(language.name)
                                val detail = if (language.nativeName == language.name) language.code
                                    else "${language.nativeName} · ${language.code}"
                                Text(detail, style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (active) Icon(painterResource(R.drawable.ic_check), null, Modifier.size(18.dp))
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.cancel)) } },
    )
}
