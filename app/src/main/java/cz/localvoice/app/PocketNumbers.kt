package cz.localvoice.app

// The two tokenizers expect spoken forms. Keep leading zeros and long identifiers intact.
private val csUnits = "nula jedna dva tři čtyři pět šest sedm osm devět deset jedenáct dvanáct třináct čtrnáct patnáct šestnáct sedmnáct osmnáct devatenáct".split(' ')
private val enUnits = "zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen seventeen eighteen nineteen".split(' ')
private val csTens = "_ _ dvacet třicet čtyřicet padesát šedesát sedmdesát osmdesát devadesát".split(' ')
private val enTens = "_ _ twenty thirty forty fifty sixty seventy eighty ninety".split(' ')
private val csHundreds = listOf("", "sto", "dvě stě", "tři sta", "čtyři sta", "pět set", "šest set", "sedm set", "osm set", "devět set")
private val digits = Regex("[0-9]+")

internal fun pocketNumbers(text: String, tag: String): String {
    val cs = tag == "cs"
    val units = if (cs) csUnits else enUnits
    val tens = if (cs) csTens else enTens
    fun small(n: Int): String = when {
        n < 20 -> units[n]
        n < 100 -> tens[n / 10] + if (n % 10 == 0) "" else " " + units[n % 10]
        else -> (if (cs) csHundreds[n / 100] else units[n / 100] + " hundred") +
            if (n % 100 == 0) "" else " " + small(n % 100)
    }
    return digits.replace(text) { match ->
        val raw = match.value
        if (raw.startsWith('0') || raw.length > 6) return@replace raw.map { units[it.digitToInt()] }.joinToString(" ")
        val value = raw.toInt()
        val thousands = value / 1000
        if (thousands == 0) return@replace small(value)
        val prefix = when {
            !cs -> small(thousands) + " thousand"
            thousands == 1 -> "tisíc"
            thousands < 5 -> small(thousands) + " tisíce"
            else -> small(thousands) + " tisíc"
        }
        prefix + if (value % 1000 == 0) "" else " " + small(value % 1000)
    }
}
