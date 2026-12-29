package cz.localvoice.app

// The two tokenizers expect spoken forms. Keep leading zeros and long identifiers intact.
private val csUnits = "nula jedna dva tři čtyři pět šest sedm osm devět deset jedenáct dvanáct třináct čtrnáct patnáct šestnáct sedmnáct osmnáct devatenáct".split(' ')
private val enUnits = "zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen seventeen eighteen nineteen".split(' ')
private val csTens = "_ _ dvacet třicet čtyřicet padesát šedesát sedmdesát osmdesát devadesát".split(' ')
private val enTens = "_ _ twenty thirty forty fifty sixty seventy eighty ninety".split(' ')
private val csHundreds = listOf("", "sto", "dvě stě", "tři sta", "čtyři sta", "pět set", "šest set", "sedm set", "osm set", "devět set")
private val csDays = ("prvního druhého třetího čtvrtého pátého šestého sedmého osmého devátého desátého jedenáctého dvanáctého " +
    "třináctého čtrnáctého patnáctého šestnáctého sedmnáctého osmnáctého devatenáctého").split(' ')
private val csMonths = "ledna února března dubna května června července srpna září října listopadu prosince".split(' ')
private val digits = Regex("[0-9]+")
// Android's regex engine counts no-break spaces as whitespace, the JVM does not.
private const val GAP = """[\s\u00a0\u202f]"""
private const val DAY = """(0?[1-9]|[12]\d|3[01])"""
private const val MONTH = """(0?[1-9]|1[0-2])"""
// "15.3.2026", "15. 3." and "25. prosince". Without a space or a year, "8.1." is a version or a section.
private val csDate = Regex("""(?<![\d.])$DAY\.(?:$GAP?$MONTH\.$GAP?(?=\d{4}(?!\d))|""" +
    """$GAP$MONTH\.(?=$GAP|$|[,;)])(?!$GAP*(?:a|až|nebo|,)$GAP*\d)$GAP*|""" +
    """$GAP?(?=(?:${csMonths.joinToString("|")})(?!\p{L})))""")
private val csGrouped = Regex("""(?<![\d,.])(?<!\d$GAP)[1-9]\d{0,2}(?:$GAP\d{3})+(?!\d)""")
private val enGrouped = Regex("""(?<![\d,.])[1-9]\d{0,2}(?:,\d{3})+(?!\d)""")
private val csDecimal = Regex("""(?<![\d,.])(\d{1,6}),(\d{1,3})(?!\d|,\d)""")
private val enDecimal = Regex("""(?<![\d,.])([1-9]\d{0,2}(?:,\d{3})+|\d{1,6})\.(\d{1,6})(?!\d|\.\d)""")
private val percent = Regex("""(?<=\d)$GAP?%""")

private fun csDay(day: Int): String = when {
    day < 20 -> csDays[day - 1]
    day == 20 -> "dvacátého"
    day < 30 -> "dvacátého " + csDays[day - 21]
    day == 30 -> "třicátého"
    else -> "třicátého prvního"
}

// Three space-separated triples are usually a Czech phone number.
private fun joinCzechGroups(grouped: String): String {
    val number = grouped.filter(Char::isDigit)
    if (number.length !in 7..8) return number
    val rest = number.takeLast(6).toInt()
    val count = number.dropLast(6).toInt()
    val millions = if (count == 1) "milion" else if (count < 5) "$count miliony" else "$count milionů"
    return millions + if (rest == 0) "" else " $rest"
}

private fun expandCzech(text: String): String {
    val dated = csDate.replace(text) { match ->
        val month = match.groupValues.drop(2).firstNotNullOfOrNull(String::toIntOrNull)?.let { csMonths[it - 1] + " " }.orEmpty()
        "${csDay(match.groupValues[1].toInt())} $month"
    }.trimEnd()
    val joined = csGrouped.replace(dated) { joinCzechGroups(it.value) }
    return csDecimal.replace(joined) { match ->
        val (whole, fraction) = match.destructured
        when (val value = whole.toInt()) {
            0, 1 -> "$value celá $fraction"
            2 -> "dvě celé $fraction"
            3, 4 -> "$value celé $fraction"
            else -> "$whole celých $fraction"
        }
    }.replace(percent, " procent")
}

private val scales = listOf("", " thousand", " million", " billion", " trillion")

private fun expandEnglish(text: String): String {
    val decimals = enDecimal.replace(text.replace(percent, " percent"), "$1 point $2")
    return enGrouped.replace(decimals) { match ->
        val groups = match.value.split(',')
        if (groups.size > scales.size) return@replace match.value.replace(",", "")
        groups.mapIndexedNotNull { i, group ->
            group.toInt().takeIf { it != 0 }?.let { "$it" + scales[groups.lastIndex - i] }
        }.joinToString(" ")
    }
}

internal fun pocketNumbers(source: String, tag: String): String {
    val cs = tag == "cs"
    val text = if (cs) expandCzech(source) else expandEnglish(source)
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
