package cz.localvoice.app

import android.graphics.Point
import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.os.Parcelable
import android.text.InputType
import android.view.accessibility.AccessibilityNodeInfo
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadows.ShadowAccessibilityNodeInfo
import org.robolectric.util.ReflectionHelpers

private const val CHARACTER_LOCATIONS = AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY
private const val CHAR_WIDTH = 20
private const val LINE_HEIGHT = 50

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], shadows = [ScreenTextTest.AppNode::class])
class ScreenTextTest {
    /** Answers character location requests as an app would, and fails the test when protected text is read. */
    @Implements(AccessibilityNodeInfo::class)
    class AppNode : ShadowAccessibilityNodeInfo() {
        @field:RealObject lateinit var node: AccessibilityNodeInfo

        @Implementation override fun getText(): CharSequence? {
            if (node.isPassword || node.viewIdResourceName == SECRET) throw AssertionError("Protected text was read")
            return super.getText()
        }

        @Implementation fun refreshWithExtraData(key: String, arguments: Bundle): Boolean {
            val text = super.getText()?.toString().orEmpty()
            val start = arguments.getInt(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_START_INDEX, -1)
            val length = arguments.getInt(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_LENGTH, -1)
            requests += start to length
            if (text in gone) return false
            node.extras.remove(key)
            val boxes = layouts[text]
            if (key == CHARACTER_LOCATIONS && boxes != null && length > 0 && start in text.indices) {
                val answered = answerLength?.invoke(length) ?: length
                node.extras.putParcelableArray(key, Array<Parcelable?>(answered) { boxes.getOrNull(start + it) })
            }
            onRefresh?.invoke(node)
            return true
        }
    }

    companion object {
        const val SECRET = "reader:id/secret"
        val layouts = HashMap<String, Array<RectF?>>()
        val requests = ArrayList<Pair<Int, Int>>()
        val gone = HashSet<String>()
        var onRefresh: ((AccessibilityNodeInfo) -> Unit)? = null
        var answerLength: ((Int) -> Int)? = null
    }

    private val screen = Rect(0, 0, 1080, 2000)

    @BeforeTest fun reset() {
        layouts.clear()
        requests.clear()
        gone.clear()
        onRefresh = null
        answerLength = null
    }

    private fun node(
        text: String?,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        edit: AccessibilityNodeInfo.() -> Unit = {},
    ): AccessibilityNodeInfo = AccessibilityNodeInfo.obtain().apply {
        packageName = "reader"
        isVisibleToUser = true
        setBoundsInScreen(Rect(left, top, right, bottom))
        this.text = text
        edit()
    }

    private fun row(text: String?, top: Int, bottom: Int, edit: AccessibilityNodeInfo.() -> Unit = {}) =
        node(text, 0, top, 1080, bottom, edit)

    private fun AccessibilityNodeInfo.with(vararg children: AccessibilityNodeInfo) = apply {
        children.forEach { shadowOf(this).addChild(it) }
    }

    private fun window(vararg children: AccessibilityNodeInfo) = row(null, 0, 2000).with(*children)

    private fun read(root: AccessibilityNodeInfo, start: Point? = null) = ScreenText.collect(root, screen, start)

    /** Boxes for text set from ([left], [top]) in lines of [perLine] characters. */
    private fun boxes(text: String, left: Int, top: Int, perLine: Int, rtl: Boolean = false): Array<RectF?> =
        Array(text.length) { index ->
            val column = index % perLine
            val x = left + (if (rtl) perLine - 1 - column else column) * CHAR_WIDTH
            val y = top + index / perLine * LINE_HEIGHT
            RectF(x.toFloat(), y.toFloat(), (x + CHAR_WIDTH).toFloat(), (y + LINE_HEIGHT).toFloat())
        }

    /** Lets the node report where its characters are. */
    private fun AccessibilityNodeInfo.laidOut(boxes: Array<RectF?>) = apply {
        availableExtraData = listOf(CHARACTER_LOCATIONS)
        layouts[text.toString()] = boxes
    }

    private fun words(range: IntRange, separator: String = " ") = range.joinToString(separator) { "word%04d".format(it) }

    @Test fun readsEachVisibleBlockOnItsOwnLineInTreeOrder() {
        val root = window(
            row("Inbox", 0, 100),
            row(null, 100, 500).with(row("First message", 100, 300), row("Second message", 300, 500)),
            row("Compose", 1900, 2000),
        )
        assertEquals("Inbox\nFirst message\nSecond message\nCompose", read(root))
        assertTrue(requests.isEmpty(), "Short single lines need no character positions")
        assertTrue(shadowOf(root).performedActions.isEmpty())
    }

    @Test fun skipsTextThatIsNotOnScreen() {
        val root = window(
            row("Hidden", 0, 100) { isVisibleToUser = false },
            row(null, 100, 200) { isVisibleToUser = false }.with(row("Child of a hidden view", 100, 200)),
            row("Below the screen", 2100, 2200),
            node("Left of the screen", -500, 200, 0, 300),
            node("Without a size", 100, 300, 100, 400),
            row("Shown", 400, 500),
        )
        assertEquals("Shown", read(root))
    }

    @Test fun anUnsuitableWindowOrViewportGivesNothing() {
        val root = window(row("Shown", 0, 100))
        assertEquals("", ScreenText.collect(root, Rect(), null))
        assertEquals("", ScreenText.collect(root, Rect(0, 500, 1080, 2000), null))
        assertEquals("Shown", ScreenText.collect(root, Rect(0, 50, 1080, 60), null))
        root.isVisibleToUser = false
        assertEquals("", read(root))
        assertEquals("", read(window()))
    }

    @Test fun scrollingContainersAndTheWindowClipTheirContent() {
        val pager = node(null, 100, 300, 900, 500) { isScrollable = true }.with(
            node("Current page", 100, 300, 900, 500),
            // The next page peeks into the screen but lies outside its pager.
            node("Next page", 900, 300, 1700, 500),
        )
        val list = row(null, 200, 1000) { isScrollable = true }.with(
            row("Scrolled above", 150, 200),
            row("Row one", 200, 300),
            pager,
            row("Scrolled below", 1000, 1100),
        )
        // A plain parent does not clip: a badge may be drawn outside it.
        val toolbar = node(null, 0, 0, 500, 100).with(node("Badge", 500, 0, 600, 100))
        // In split screen the window covers half of the display.
        val root = row(null, 0, 1500).with(toolbar, list, row("Footer", 1400, 1500), row("Other app", 1500, 1600))
        assertEquals("Badge\nRow one\nCurrent page\nFooter", read(root))
    }

    @Test fun protectedFieldsAreSkippedWithoutReadingThem() {
        fun secret(type: Int, top: Int) = row("hunter2", top, top + 100) {
            inputType = type
            viewIdResourceName = SECRET
        }
        val root = window(
            row("Sign in", 0, 100),
            row("hunter2", 100, 200) { isPassword = true }.with(row("Strength: weak", 100, 200)),
            row("Password", 200, 300) {
                isPassword = true
                isShowingHintText = true
            },
            secret(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD, 300),
            secret(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, 400),
            secret(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD, 500),
            secret(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD, 600),
            row("Dear Ann", 700, 800) {
                isEditable = true
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            },
            row("42", 800, 900) { inputType = InputType.TYPE_CLASS_NUMBER },
        )
        assertEquals("Sign in\nDear Ann\n42", read(root))
    }

    @Test fun contentOfAnotherWindowOrAppIsSkipped() {
        val root = window(
            row("Own text", 0, 100),
            row("Saved card ending 4242", 100, 200) { packageName = "autofill" },
            row(null, 200, 300) { packageName = "autofill" }.with(row("Nested in a foreign view", 200, 300)),
            row("Embedded window", 300, 400).also { ReflectionHelpers.setField(it, "mWindowId", 9) },
        )
        assertEquals("Own text", read(root))
    }

    @Test fun aParentLabelDoesNotRepeatItsChildren() {
        val root = window(
            row(null, 0, 100) { contentDescription = "Ann, See you at five" }
                .with(node("Ann", 0, 0, 300, 100), node("See you at five", 300, 0, 1080, 100)),
            row("Total 42 EUR", 100, 200).with(node("Total", 0, 100, 300, 200), node("42 EUR", 300, 100, 1080, 200)),
            row("Total", 200, 300).with(node("Total due today", 0, 200, 300, 300)),
            row("Checkout", 300, 400).with(node("3", 900, 300, 1080, 400)),
            row(null, 400, 500) { contentDescription = "Label drawn by Flutter" },
            row(null, 500, 600) {
                className = "android.widget.ImageView"
                contentDescription = "Avatar of Ann"
            },
            row("Visible", 600, 700) { contentDescription = "Spoken instead" },
            row("   ", 700, 800) { contentDescription = "Described" },
        )
        assertEquals(
            "Ann\nSee you at five\nTotal\n42 EUR\nTotal due today\nCheckout\n3\nLabel drawn by Flutter\nVisible\nDescribed",
            read(root),
        )
    }

    @Test fun whitespaceIsTidiedAndBlocksWithoutWordsAreDropped() {
        val root = window(
            row("  Line one \t with   gaps \r\n\n\n  Line two end ￼ ", 0, 100),
            row("•••• ••••", 100, 200),
            row("", 200, 300),
            row("—", 300, 400),
            row("42", 400, 500),
        )
        assertEquals("Line one with gaps\nLine two end\n42", read(root))
    }

    private val sixLines = (0..5).joinToString("") { "l${it}a l${it}b\n" }

    /** Six lines from y=100 inside a list that shows y=200 to y=320, so two whole lines and a sliver are visible. */
    private fun partlyScrolled(boxes: Array<RectF?>) = window(
        row(null, 200, 320) { isScrollable = true }.with(row(sixLines, 200, 320).laidOut(boxes)),
        row("Below", 320, 400),
    )

    @Test fun onlyTheVisibleLinesOfAPartlyScrolledTextAreRead() {
        val all = boxes(sixLines, 0, 100, perLine = 8)
        val visible = Rect(0, 200, 1080, 320)
        val variants = mapOf(
            "boxes for every character" to all,
            "no box for a hidden character" to Array(all.size) { i ->
                all[i]?.takeIf { RectF.intersects(it, RectF(visible)) }
            },
            "an empty box at the edge for a hidden character" to Array(all.size) { i ->
                val box = all[i] ?: return@Array null
                if (box.bottom <= visible.top) RectF(box.left, 200f, box.right, 200f)
                else if (box.top >= visible.bottom) RectF(box.left, 320f, box.right, 320f)
                else box
            },
        )
        for ((name, answer) in variants) {
            reset()
            // The line from y=300 to y=350 is less than half visible, so it is not read.
            assertEquals("l2a l2b\nl3a l3b\nBelow", read(partlyScrolled(answer)), name)
            assertEquals(listOf(0 to sixLines.length), requests, name)
        }
    }

    @Test fun hiddenLineEndingsAreNotReadBetweenVisibleWords() {
        val text = "one hidden\ntwo hidden"
        val positions = boxes(text, 0, 0, perLine = 11)
        fun content() = window(node(text, 0, 0, 3 * CHAR_WIDTH, 2 * LINE_HEIGHT) {
            isScrollable = true
        }.laidOut(positions))
        assertEquals("one\ntwo", read(content()))
        for (i in positions.indices) if (i % 11 >= 3) positions[i] = null
        assertEquals("one\ntwo", read(content(), Point(CHAR_WIDTH, 10)))
        assertEquals("two", read(content(), Point(CHAR_WIDTH, LINE_HEIGHT + 10)))
    }

    @Test fun onlyCompleteWordsSurviveHorizontalClipping() {
        val text = "repay now payment"
        val root = window(node(text, 2 * CHAR_WIDTH, 0, 13 * CHAR_WIDTH, LINE_HEIGHT) {
            isScrollable = true
        }.laidOut(boxes(text, 0, 0, perLine = text.length)))
        assertEquals("now", read(root))
    }

    @Test fun aCollapsedSuffixIsNotSpoken() {
        for ((text, cut, expected) in listOf(
            Triple("visible hidden", 7, "visible"),
            Triple("visible partialwifi", 11, "visible"),
            Triple("visible wifi!", 11, "visible"),
            Triple("visible हिन्दी", 10, "visible हि"),
        )) {
            val positions = boxes(text, 0, 0, perLine = text.length)
            for (i in cut until text.length) positions[i]?.apply { right = left }
            assertEquals(expected, read(window(row(text, 0, LINE_HEIGHT) { isScrollable = true }.laidOut(positions))))
        }
    }

    @Test fun aZeroWidthLetterInsideALigatureKeepsTheWholeWord() {
        val text = "the first office file staff only wifi"
        val positions = boxes(text, 0, 0, perLine = text.length)
        for (i in 1 until text.length) {
            if (text[i - 1] == 'f' && text[i] in "if") positions[i]?.apply { right = left }
        }
        assertEquals(text, read(window(row(text, 0, LINE_HEIGHT) { isScrollable = true }.laidOut(positions))))
    }

    @Test fun joinedLettersStayIntactAtWordAndLineEndings() {
        val text = "لا प्र infor\u00admation wifi"
        val positions = boxes(text, 0, 0, perLine = text.length)
        for (i in listOf(1, 4, 5, text.indexOf('\u00ad'), text.lastIndex)) positions[i]?.apply { right = left }
        assertEquals(text, read(window(row(text, 0, LINE_HEIGHT) { isScrollable = true }.laidOut(positions))))
    }

    @Test fun marksAndSoftHyphensCanFollowAnAlreadyJoinedLetter() {
        for ((text, joined) in listOf(
            "श्री गणेश" to listOf(1, 2, 3, 7),
            "प्रेम" to listOf(1, 2, 3),
            "أهلاً بك" to listOf(3, 4),
            "أهلًا" to listOf(3, 4),
            "لَا" to listOf(1, 2),
            "de\u00adfi\u00adni\u00adtion" to listOf(2, 4, 5, 8),
            "Schiff\u00adfahrt" to listOf(5, 6),
        )) {
            val positions = boxes(text, 0, 0, perLine = text.length)
            for (i in joined) positions[i]?.apply { right = left }
            assertEquals(text, read(window(row(text, 0, LINE_HEIGHT) { isScrollable = true }.laidOut(positions))))
        }
    }

    @Test fun zeroWidthAccentsStayAttachedToTheirVisibleLetters() {
        val text = "re\u0301sume\u0301s"
        val positions = boxes(text, 0, 0, perLine = text.length)
        for (i in text.indices) if (text[i] == '\u0301') positions[i]?.apply { right = left }
        assertEquals(text, read(window(row(text, 0, LINE_HEIGHT) { isScrollable = true }.laidOut(positions))))
    }

    @Test fun aTextWithNoVisibleCharacterIsNotRead() {
        // Only the padding above the first line is on screen.
        val root = window(
            row(null, 0, 100) { isScrollable = true }
                .with(row(sixLines, 0, 100).laidOut(boxes(sixLines, 0, 100, perLine = 8))),
            row("Below", 100, 200),
        )
        assertEquals("Below", read(root))
    }

    @Test fun aLongTextIsSearchedInBoundedSteps() {
        val text = (0 until 500).joinToString("") { "word%04d  ".format(it) }
        fun showing(firstLine: Int, lines: Int) = window(
            row(null, 0, lines * LINE_HEIGHT) { isScrollable = true }.with(
                row(text, 0, lines * LINE_HEIGHT).laidOut(boxes(text, 0, -firstLine * LINE_HEIGHT, perLine = 10)),
            ),
        )
        assertEquals(words(300..302), read(showing(300, 3)))
        assertEquals(listOf(0 to 2000, 2000 to 2000), requests, "Reading stops once the visible part has ended")

        reset()
        assertEquals(words(199..200), read(showing(199, 2)), "The visible part may span two requests")
        assertEquals(listOf(0 to 2000, 2000 to 2000), requests)

        reset()
        assertEquals(words(498..499), read(showing(498, 2)))
        assertEquals(listOf(0 to 2000, 2000 to 2000, 4000 to 1000), requests)
    }

    @Test fun theSearchForVisibleCharactersHasABudgetForTheWholeScreen() {
        val endless = (0 until 4000).joinToString("") { "long%04d  ".format(it) }
        val later = (0 until 300).joinToString("") { "word%04d  ".format(it) }
        val root = window(
            row(null, 0, 100) { isScrollable = true }
                .with(row(endless, 0, 100).laidOut(boxes(endless, 0, -3990 * LINE_HEIGHT, perLine = 10))),
            row("After", 100, 200),
            row(later, 200, 400).laidOut(boxes(later, 0, 200, perLine = 1000)),
        )
        // The visible end of the first text is beyond the budget, so that text is skipped and not guessed.
        assertEquals("After\n" + words(0..199), read(root))
        assertEquals(16, requests.size)
        assertEquals(30_000 to 2000, requests.last())
    }

    @Test fun everyLongParagraphIsLocatedUntilTheBudgetIsSpent() {
        val paragraphs = (0 until 18).map { "Paragraph %02d ".format(it) + "x".repeat(90) }
        val root = window(*Array(paragraphs.size) { i ->
            row(paragraphs[i], i * 100, i * 100 + 100).laidOut(boxes(paragraphs[i], 0, i * 100, perLine = 54))
        })
        assertEquals(paragraphs.joinToString("\n"), read(root))
        assertEquals(16, requests.size)
    }

    @Test fun aTextWithoutCharacterPositionsIsReadFromItsStartUpToALimit() {
        val text = (0 until 300).joinToString("") { "word%04d  ".format(it) }
        assertEquals(words(0..199), read(window(row(text, 0, 2000))))
        assertTrue(requests.isEmpty())

        // An app may advertise character positions and still not answer.
        assertEquals(words(0..199), read(window(row(text, 0, 2000) { availableExtraData = listOf(CHARACTER_LOCATIONS) })))
        assertEquals(listOf(0 to 2000), requests)
        answerLength = { it - 1 }
        assertEquals(words(0..199), read(window(row(text, 0, 2000).laidOut(boxes(text, 0, 0, perLine = 3000)))))

        val emoji = "a" + "😀".repeat(2000)
        assertEquals("a" + "😀".repeat(999), read(window(row(emoji, 0, 2000))), "A pair is never split")
    }

    @Test fun theResultAndTheWalkAreBounded() {
        val block = (0 until 50).joinToString("") { "word%04d  ".format(it) }
        val result = read(window(*Array(30) { row(block, it * 50, it * 50 + 50) }))
        val lines = result.lines()
        assertTrue(result.length <= 10_000)
        assertEquals(23, lines.size)
        assertTrue(lines.dropLast(1).all { it == words(0..49) })
        assertEquals(words(0..10), lines.last(), "The cut falls between words")

        val many = window(*Array(2500) { node("a", 0, 0, 10, 10) })
        assertEquals(List(1999) { "a" }.joinToString("\n"), read(many), "The window and 1,999 more nodes are visited")

        val chain = List(65) { row(null, 0, 2000) }
        for (depth in 0 until 64) shadowOf(chain[depth]).addChild(chain[depth + 1])
        shadowOf(chain[63]).addChild(row("Deep", 0, 100))
        shadowOf(chain[64]).addChild(row("Too deep", 100, 200))
        assertEquals("Deep", read(chain[0]))
    }

    @Test fun readingStartsAtTheTappedBlock() {
        val root = window(
            row("Title", 0, 100),
            row("Alpha", 100, 200),
            row("Beta", 300, 400),
            row("hunter2", 400, 500) { isPassword = true },
            row("Gamma", 500, 600),
            row("•••", 600, 700),
            row("Delta", 700, 800),
        )
        assertEquals("Alpha\nBeta\nGamma\nDelta", read(root, Point(10, 150)))
        assertEquals("Alpha\nBeta\nGamma\nDelta", read(root, Point(1079, 199)))
        assertEquals("Beta\nGamma\nDelta", read(root, Point(10, 350)))
        assertEquals("Delta", read(root, Point(10, 750)))
        assertEquals("", read(root, Point(10, 200)), "A blank gap")
        assertEquals("", read(root, Point(10, 450)), "A password field")
        assertEquals("", read(root, Point(10, 650)), "A block without words must not start the next one")
        assertEquals("", read(root, Point(10, 1500)), "Blank space below the content")
        assertEquals("", read(root, Point(5000, 150)), "Outside the screen")
        assertEquals("", read(root, Point(10, -1)))
        assertTrue(requests.isEmpty())
    }

    @Test fun aTapChoosesTheInnermostBlockAndNeverAProtectedOne() {
        val root = window(
            row(null, 0, 100) { contentDescription = "Ann, See you at five" }
                .with(node("Ann", 0, 0, 300, 100), node("See you at five", 300, 0, 1080, 100)),
            row("Checkout", 100, 200).with(node("3", 900, 100, 1080, 200)),
            row(null, 200, 300) { contentDescription = "Card number" }
                .with(node("4242", 0, 200, 500, 300) { isPassword = true }),
            row("Last", 300, 400),
        )
        assertEquals("See you at five\nCheckout\n3\nLast", read(root, Point(500, 50)))
        assertEquals("Checkout\n3\nLast", read(root, Point(100, 150)))
        assertEquals("3\nLast", read(root, Point(950, 150)))
        assertEquals("", read(root, Point(100, 250)), "A protected field inside a labelled row")
        assertEquals("", read(root, Point(800, 250)), "The row could repeat the value of its protected child")
    }

    @Test fun aTapInsideATextStartsAtTheTappedWord() {
        // Three lines of ten characters from (100, 300): "aaaa bbbb ", "cccc dddd " and "eeee ff".
        val text = "aaaa bbbb cccc dddd eeee ff"
        val root = window(
            row("Before", 0, 100),
            node(text, 100, 300, 300, 550).laidOut(boxes(text, 100, 300, perLine = 10)),
            row("Next", 600, 700),
        )
        assertEquals("$text\nNext", read(root, Point(110, 325)))
        assertEquals("dddd eeee ff\nNext", read(root, Point(250, 375)), "The middle of a word")
        assertEquals("cccc dddd eeee ff\nNext", read(root, Point(190, 375)), "The space after a word")
        assertEquals("ff\nNext", read(root, Point(290, 425)), "Beside a short last line")
        assertEquals("", read(root, Point(150, 500)), "Padding below the last line")
        assertEquals(List(5) { 0 to text.length }, requests)

        reset()
        assertEquals("Before\n$text\nNext", read(root), "A short single line is read whole without a request")
        assertTrue(requests.isEmpty())
    }

    @Test fun aTapInAPartlyScrolledTextIgnoresHiddenLines() {
        val root = partlyScrolled(boxes(sixLines, 0, 100, perLine = 8))
        assertEquals("l3b\nBelow", read(root, Point(90, 275)))
        assertEquals("l2a l2b\nl3a l3b\nBelow", read(root, Point(10, 225)))
        assertEquals("", read(root, Point(10, 310)), "A line that is mostly hidden")
    }

    @Test fun rightToLeftTextKeepsTheAppsOrderAndFindsTheTappedWord() {
        val shalom = "שלום"
        val olam = "עולם"
        // A right-to-left row lists its start, the right item, first.
        val items = row(null, 0, 100).with(node(shalom, 600, 0, 1000, 100), node(olam, 100, 0, 500, 100))
        // Two lines of eight characters set from the right edge: three-letter words 0 and 1, then 2 and 3.
        val hebrew = listOf("אבג", "דהו", "זחט", "יכל")
        val text = hebrew.joinToString(" ")
        val root = window(items, node(text, 100, 300, 260, 400).laidOut(boxes(text, 100, 300, perLine = 8, rtl = true)))
        assertEquals("$shalom\n$olam\n$text", read(root))
        assertEquals(text, read(root, Point(250, 325)), "The right end of the first line is its start")
        assertEquals(hebrew.drop(1).joinToString(" "), read(root, Point(150, 325)))
        assertEquals(hebrew[3], read(root, Point(105, 375)), "Left of a short line is its end")
    }

    @Test fun aSurrogatePairAtTheEdgeOfTheVisiblePartStaysWhole() {
        val face = "😀"
        fun visible(text: String, range: IntRange, top: Float) = Array(text.length) { i ->
            if (i in range) RectF(i * 20f, top, i * 20f + 20f, top + 50f) else null
        }
        val leading = "${face}b"
        val trailing = "c$face"
        val root = window(
            row(leading, 0, 50) { isScrollable = true }.laidOut(visible(leading, 1..2, 0f)),
            row(trailing, 50, 100) { isScrollable = true }.laidOut(visible(trailing, 0..1, 50f)),
        )
        assertEquals("$leading\n$trailing", read(root))
    }

    @Test fun mergedAncestorsCannotReadBackAProtectedChild() {
        val root = window(
            row(null, 0, 200) { contentDescription = "Repeated secret" }.with(
                row("Repeated secret", 0, 100) { viewIdResourceName = SECRET }.with(
                    row("secret", 0, 100) { isPassword = true },
                ),
                row("Public", 100, 200),
            ),
        )
        assertEquals("Public", read(root))
        assertEquals("", read(root, Point(10, 50)))
    }

    @Test fun aHintIsReadWithoutAskingForCharacterPositions() {
        val root = window(
            row("Search mail", 0, 100) {
                isEditable = true
                isScrollable = true
                isShowingHintText = true
                availableExtraData = listOf(CHARACTER_LOCATIONS)
            },
        )
        assertEquals("Search mail", read(root))
        assertEquals("Search mail", read(root, Point(500, 50)))
        assertTrue(requests.isEmpty())
    }

    @Test fun aTextThatChangesWhileItIsLocatedIsSkipped() {
        val paragraph = "Paragraph " + "x".repeat(90)
        fun root() = window(
            row("Before", 0, 100),
            row(paragraph, 100, 200).laidOut(boxes(paragraph, 0, 100, perLine = 50)),
            row("After", 200, 300),
        )
        assertEquals("Before\n$paragraph\nAfter", read(root()))

        gone += paragraph
        assertEquals("Before\nAfter", read(root()), "The view is gone")
        assertEquals("", read(root(), Point(10, 150)))
        gone.clear()

        onRefresh = { it.text = "Replaced " + "y".repeat(90) }
        assertEquals("Before\nAfter", read(root()), "The text was replaced")

        onRefresh = { it.isVisibleToUser = false }
        assertEquals("Before\nAfter", read(root()), "The view was hidden")

        // The shadow fails the test if the text of a password field is read.
        onRefresh = { it.isPassword = true }
        assertEquals("Before\nAfter", read(root()), "The field became a password field")
        assertEquals("", read(root(), Point(10, 150)))
    }
}
