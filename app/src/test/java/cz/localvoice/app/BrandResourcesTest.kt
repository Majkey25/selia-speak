package cz.localvoice.app

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BrandResourcesTest {
    @Test
    fun localizedDisclosuresUseTheCurrentAppName() {
        val oldName = Regex("""\bSeli[aeiuí]\b""", RegexOption.IGNORE_CASE)
        for (locale in listOf("values", "values-cs")) {
            val files = File("src/main/res", locale).listFiles().orEmpty().filter { it.extension == "xml" }
            assertTrue(files.isNotEmpty(), locale)
            for (file in files) {
                val text = file.readText()
                assertFalse(oldName.containsMatchIn(text), file.path)
            }
        }
    }
}
