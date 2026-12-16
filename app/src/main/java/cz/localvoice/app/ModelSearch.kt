package cz.localvoice.app

import java.text.Normalizer
import java.util.Locale

private val accents = Regex("[\\u0300-\\u036f]+")
private val spaces = Regex("\\s+")

internal fun String.searchKey(): String =
    Normalizer.normalize(trim().lowercase(Locale.ROOT).replace('_', '-'), Normalizer.Form.NFD).replace(accents, "")

internal fun Locale.languageAliases(display: Locale): String =
    listOf(toLanguageTag(), getDisplayName(display), getDisplayName(Locale.ENGLISH), getDisplayName(this))
        .distinct().joinToString("\n")

internal data class LanguageOption(val code: String, val name: String, val aliases: String)

internal fun languageOptions(codes: Collection<String>, display: Locale): List<LanguageOption> =
    codes.map { code ->
        val language = Locale.forLanguageTag(code)
        val name = language.getDisplayName(display).ifBlank { code }.replaceFirstChar { it.titlecase(display) }
        LanguageOption(code, name, (code + "\n" + language.languageAliases(display)).searchKey())
    }.sortedBy { it.name }

/** Build once off the UI thread. Many speech models share the same languages. */
internal class ModelSearch(models: List<ModelSpec>, locale: Locale) {
    private val codes: Set<String>
    private val entries: List<Pair<ModelSpec, String>>

    init {
        codes = models.flatMap(ModelSpec::languages).toSet()
        val names = codes.associateWith { code ->
            code + "\n" + Locale.forLanguageTag(code).languageAliases(locale)
        }
        entries = models.map { model ->
            val fields = listOf(model.name, model.id, model.family.name) +
                model.languages.map(names::getValue) + model.languageVariants
            model to fields.joinToString("\n").searchKey()
        }
    }

    fun matchingIds(query: String): Set<String> {
        val terms = query.searchKey().split(spaces).filter(String::isNotEmpty).distinct()
        return entries.mapNotNullTo(mutableSetOf()) { (model, fields) ->
            model.id.takeIf {
                terms.all { term ->
                    // In "parakeet ar", ar means Arabic even though it also occurs in the model name.
                    if (terms.size > 1 && term.length == 2 && term in codes) term in model.languages
                    else term in fields
                }
            }
        }
    }
}
