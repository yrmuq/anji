package com.yrmuq.anji.core.typing

import com.yrmuq.anji.core.dict.AospBinaryDict
import com.yrmuq.anji.core.dict.TextWordlistDict
import com.yrmuq.anji.core.dict.TrieDictionary
import com.yrmuq.anji.core.layout.EnglishLanguagePack
import com.yrmuq.anji.core.layout.LayoutBuilder
import com.yrmuq.anji.core.layout.LayoutGeometry
import com.yrmuq.anji.core.layout.RussianLanguagePack
import com.yrmuq.anji.core.personal.PersonalDictionary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class SpatialTypingEngineTest {

    private val decoder = SpatialBeamDecoder()

    private fun ruGeometry(): LayoutGeometry =
        LayoutBuilder.computeGeometry(RussianLanguagePack.letterRows, 1080f, 1080f * LayoutBuilder.GRID_HEIGHT_RATIO)

    private fun enGeometry(): LayoutGeometry =
        LayoutBuilder.computeGeometry(EnglishLanguagePack.letterRows, 1080f, 1080f * LayoutBuilder.GRID_HEIGHT_RATIO)

    private fun tapFor(geometry: LayoutGeometry, ch: Char, dxRatio: Float = 0f, dyRatio: Float = 0f): TouchSample {
        val b = geometry.keyForChar(ch) ?: error("Missing key $ch")
        val x = b.centerX + dxRatio * geometry.averageKeyWidth
        val y = b.centerY + dyRatio * geometry.averageKeyHeight
        val landed = geometry.findKeyAt(x, y)?.spec?.output?.firstOrNull() ?: ch
        return TouchSample(x, y, landed)
    }

    @Test
    fun savedWordsUseTheSameCorrectionsAsFrequentWords() {
        for ((loc, spelling, typos) in listOf(
            Triple("ru", "анжиклава", listOf("анжиклавп", "ажниклава", "анжклава", "анжикллава",
                "анжикла", "анжиклввп", "анжиклыва", "анжиклаза")),
            Triple("en", "brightfox", listOf("brigthfox", "brightfoxx", "brighfox", "brifhtfoc", "brightfo")),
        )) {
            val geom = if (loc == "ru") ruGeometry() else enGeometry()
            val regular = TextWordlistDict.parse("$spelling 255".byteInputStream(), loc)
            val personal = PersonalDictionary().apply { addExplicit(spelling, loc) }
            for (typed in typos) {
                val taps = typed.map { tapFor(geom, it) }
                val fromRegular = decoder.decode(taps, typed, loc, geom, AdaptiveTouchProfile(), regular,
                    PersonalDictionary(), null)
                val fromSaved = decoder.decode(taps, typed, loc, geom, AdaptiveTouchProfile(), null,
                    personal, null)
                assertEquals(typed, spelling, fromRegular.autocorrectWord)
                assertEquals(typed, fromRegular.autocorrectWord, fromSaved.autocorrectWord)
                assertTrue(fromSaved.suggestions.first().isFromPersonal)
            }
        }
    }

    @Test
    fun savedWordsWinEqualMissesAndUsageBreaksTies() {
        val geom = enGeometry()
        val dict = TextWordlistDict.parse("west 150".byteInputStream(), "en")
        val saved = PersonalDictionary()
        // E is halfway between W and R.
        val taps = "eest".map { tapFor(geom, it) }
        fun correction() = decoder.decode(taps, "eest", "en", geom,
            AdaptiveTouchProfile(), dict, saved, null, suggestions = false, trailingSeparator = " ").autocorrectWord
        assertEquals("west", correction())
        saved.addExplicit("rest", "en")
        assertEquals("rest", correction())
        saved.addExplicit("west", "en")
        repeat(20) { saved.recordKnownWordUse("west", "en") }
        assertEquals("west", correction())
        repeat(40) { saved.recordKnownWordUse("rest", "en") }
        assertEquals("rest", correction())
    }

    @Test
    fun savedSpellingsCompeteWithRealWordsButProtectIntentionalInput() {
        val geom = ruGeometry()
        val ru = AospBinaryDict.fromFile(assetFile("main_ru.dict"), fallbackLocale = "ru")
        val saved = PersonalDictionary().apply { addExplicit("Анжи", "ru") }
        fun decode(word: String) = decoder.decode(word.map { tapFor(geom, it) }, word, "ru", geom,
            AdaptiveTouchProfile(), ru, saved, null, suggestions = false, trailingSeparator = " ")
        assertEquals("Анжи", decode("анди").autocorrectWord)
        assertEquals("Анжи", decode("анзи").autocorrectWord)
        assertEquals("Анжи", decode("анхи").autocorrectWord)
        assertNull(decode("Анжи").autocorrectWord)
        assertNull(decode("АНДИ").autocorrectWord)
        saved.addExplicit("анди", "ru")
        assertNull(decode("анди").autocorrectWord)
        saved.addExplicit("кот", "ru")
        assertNull(decode("кит").autocorrectWord)
        saved.addExplicit("привэт", "ru")
        assertEquals("привет", decode("привкт").autocorrectWord)
    }

    @Test
    fun savedWordRankingTracksUsageDeletionAndRestoreWithoutLeakingAcrossLayouts() {
        val geom = enGeometry()
        val personal = PersonalDictionary()
        fun decode(word: String) = decoder.decode(word.map { tapFor(geom, it) }, word, "en", geom,
            AdaptiveTouchProfile(), null, personal, null)
        personal.addExplicit("BrightFox", "ru")
        assertNull(decode("brigthfox").autocorrectWord)
        personal.addExplicit("BrightFox", "en")
        val first = decode("brigthfox")
        assertEquals("BrightFox", first.autocorrectWord)
        personal.recordKnownWordUse("brightfox", "en")
        assertTrue(decode("brigthfox").suggestions.first().score > first.suggestions.first().score)
        val backup = personal.exportJson()
        personal.removeOrBlock("BrightFox", "en")
        assertNull(decode("brigthfox").autocorrectWord)
        personal.addExplicit("bright", "en")
        personal.importJson(backup, merge = false)
        assertEquals("BrightFox", decode("brigthfox").autocorrectWord)
        assertNull(decode("brigth").autocorrectWord)
        personal.clearAll()
        assertNull(decode("brigthfox").autocorrectWord)
    }

    @Test
    fun recognizesAdjacentSwapsAcrossBundledDictionarySegments() {
        for ((loc, words) in listOf(
            "ru" to listOf("единственное", "клавиатура", "подтверждение"),
            "en" to listOf("keyboard", "dictionary"),
        )) {
            val dict = AospBinaryDict.fromFile(assetFile("main_$loc.dict"), fallbackLocale = loc)
            val geom = if (loc == "ru") ruGeometry() else enGeometry()
            val personal = PersonalDictionary()
            for (word in words) {
                for (i in 0 until word.lastIndex) {
                    if (word[i] == word[i + 1]) continue
                    val typo = word.replaceRange(i, i + 2, "${word[i + 1]}${word[i]}")
                    val result = decoder.decode(typo.map { tapFor(geom, it) }, typo, loc, geom,
                        AdaptiveTouchProfile(), dict, personal, null, suggestions = false, trailingSeparator = " ")
                    assertEquals(typo, word, result.autocorrectWord)
                }
            }
        }
    }

    @Test
    fun adjacentSwapsPreserveCaseAndRespectKnownSavedAndBlockedWords() {
        val ru = AospBinaryDict.fromFile(assetFile("main_ru.dict"), fallbackLocale = "ru")
        val geom = ruGeometry()
        val personal = PersonalDictionary()
        fun predict(word: String, suggestions: Boolean = false) = decoder.decode(
            word.map { tapFor(geom, it.lowercaseChar(), dxRatio = 0.18f) },
            word, "ru", geom, AdaptiveTouchProfile(), ru, personal, null,
            suggestions = suggestions, trailingSeparator = " ",
        )
        assertEquals("Единственное", predict("Едиснтвенное").autocorrectWord)
        assertNull(predict("единственное").autocorrectWord)
        assertNull(predict("кот").autocorrectWord)
        assertNull(predict("кто").autocorrectWord)
        personal.addExplicit("едиснтвенное", "ru")
        assertNull(predict("едиснтвенное").autocorrectWord)
        personal.clearAll()
        personal.removeOrBlock("единственное", "ru")
        assertTrue(predict("едиснтвенное").autocorrectWord != "единственное")
        assertTrue(predict("едиснтвенное", suggestions = true).suggestions.none { it.word == "единственное" })
    }

    @Test
    fun recoversRussianWordFromAdjacentKeyMissAndTransposition() {
        val ruDict = AospBinaryDict.fromFile(assetFile("main_ru.dict"), fallbackLocale = "ru")
        val geom = ruGeometry()
        val profile = AdaptiveTouchProfile()
        val personal = PersonalDictionary()

        // Tap "привет" where the 5th tap misses slightly left from 'е' onto 'к' ("привкт")
        val touchesMiss = listOf(
            tapFor(geom, 'п'),
            tapFor(geom, 'р'),
            tapFor(geom, 'и'),
            tapFor(geom, 'в'),
            tapFor(geom, 'к', dxRatio = 0.38f),
            tapFor(geom, 'т'),
        )
        val resMiss = decoder.decode(
            touches = touchesMiss,
            literalWord = "привкт",
            locale = "ru",
            geometry = geom,
            adaptiveProfile = profile,
            dictionary = ruDict,
            personalDictionary = personal,
            previousWord = null,
            mode = AutocorrectMode.ABYSS,
            suggestions = false, trailingSeparator = " ",
        )
        assertEquals("привет", resMiss.autocorrectWord)

        // Transposition: "првиет" -> "привет"
        val touchesSwap = "првиет".map { tapFor(geom, it) }
        val resSwap = decoder.decode(
            touches = touchesSwap,
            literalWord = "првиет",
            locale = "ru",
            geometry = geom,
            adaptiveProfile = profile,
            dictionary = ruDict,
            personalDictionary = personal,
            previousWord = null,
            mode = AutocorrectMode.ABYSS,
            suggestions = false, trailingSeparator = " ",
        )
        assertEquals("привет", resSwap.autocorrectWord)
    }

    @Test
    fun enforcesStrictLanguageSeparationUnderAbyssMode() {
        val ruDict = AospBinaryDict.fromFile(assetFile("main_ru.dict"), fallbackLocale = "ru")
        val enDict = AospBinaryDict.fromFile(assetFile("main_en.dict"), fallbackLocale = "en")
        val enGeom = enGeometry()
        val profile = AdaptiveTouchProfile()
        val personal = PersonalDictionary()

        // Abyss corrects English neighbor typo ("helo" -> "help", adjacent 'o'/'p') on EN layout
        val enTypo = decoder.decode(
            touches = "helo".map { tapFor(enGeom, it) },
            literalWord = "helo",
            locale = "en",
            geometry = enGeom,
            adaptiveProfile = profile,
            dictionary = enDict,
            personalDictionary = personal,
            previousWord = null,
            mode = AutocorrectMode.ABYSS,
            suggestions = false, trailingSeparator = " ",
        )
        assertEquals("help", enTypo.autocorrectWord)

        // Use the same length and script so only the layout can disqualify the saved word.
        val taps = "brigthfox".map { tapFor(enGeom, it) }
        fun english(suggestions: Boolean = false) = decoder.decode(
            taps, "brigthfox", "en", enGeom, profile, enDict, personal, null,
            suggestions = suggestions, trailingSeparator = " ",
        )
        val original = english()
        val suggestions = english(suggestions = true)
        personal.addExplicit("BrightFox", "ru")
        assertEquals(original, english())
        assertEquals(suggestions, english(suggestions = true))
        personal.addExplicit("BrightFox", "en")
        assertEquals("BrightFox", english().autocorrectWord)
        assertEquals("BrightFox", english(suggestions = true).suggestions.first().word)
        assertTrue(ruDict.lookupFrequency("hello") == 0)
    }

    @Test
    fun learnsAdaptiveTouchOffsetAndPersistsJson() {
        val geom = enGeometry()
        val profile = AdaptiveTouchProfile()
        val word = "hello"

        // Simulate user consistently tapping 0.25 key-widths to the right of every letter
        repeat(10) {
            val shifted = word.map { tapFor(geom, it, dxRatio = 0.25f, dyRatio = 0f) }
            profile.learnFromCommittedWord("en", word, shifted, geom)
        }

        val hBounds = geom.keyForChar('h')!!
        val rawX = hBounds.centerX + 0.25f * geom.averageKeyWidth
        val (adjX, _) = profile.adjustTouch("en", rawX, hBounds.centerY, geom, 'h')
        assertTrue("Adjusted touch should pull back toward key center", adjX < rawX - 5f)

        val exported = profile.exportJson()
        val restored = AdaptiveTouchProfile()
        restored.importJson(exported)
        val (adjRestoredX, _) = restored.adjustTouch("en", rawX, hBounds.centerY, geom, 'h')
        assertEquals(adjX, adjRestoredX, 0.5f)
    }

    @Test
    fun englishSecondRowIsCenteredWithEqualKeyWidths() {
        val geom = enGeometry()
        val q = geom.keyForChar('q')!!
        val a = geom.keyForChar('a')!!
        val l = geom.keyForChar('l')!!
        assertEquals(93.6f, q.width, 1.0f)
        assertEquals(q.width, a.width, 0.5f)
        assertEquals(q.width, l.width, 0.5f)
        assertEquals(70.8f, a.left, 1.0f)
        assertEquals(1080f - 70.8f, l.right, 1.0f)
    }

    @Test
    fun matchesReference1080pProportionsExactly() {
        val ru = ruGeometry()
        val en = enGeometry()

        // Total grid height = 558px on 1080px width; each row height = 121.5px; row gap = 24px
        assertEquals(558f, ru.height, 1.0f)
        val ruRow1 = ru.keys.subList(0, 11)
        val ruRow2 = ru.keys.subList(11, 22)
        val ruRow3 = ru.keys.subList(22, 33)
        val ruRow4 = ru.keys.subList(33, 39)

        assertEquals(18f, ruRow1.first().left, 0.5f)
        assertEquals(84f, ruRow1.first().width, 0.5f)
        assertEquals(121.5f, ruRow1.first().height, 0.5f)
        assertEquals(12f, ruRow1[1].left - ruRow1[0].right, 0.5f)
        assertEquals(24f, ruRow2.first().top - ruRow1.first().bottom, 0.5f)

        // Russian Row 3: Shift=120px, 9 letters=76px, Backspace=120px
        assertEquals(120f, ruRow3.first().width, 1.0f)
        assertEquals(76f, ruRow3[1].width, 1.0f)
        assertEquals(120f, ruRow3.last().width, 1.0f)

        // English Row 3: Shift=147px, 7 letters=94px, Backspace=147px
        val enRow3 = en.keys.subList(19, 28)
        assertEquals(147f, enRow3.first().width, 1.0f)
        assertEquals(94f, enRow3[1].width, 1.0f)
        assertEquals(147f, enRow3.last().width, 1.0f)

        // Bottom Row 4 (identical RU & EN): [147, 94, 94, 411, 94, 147]
        val expectedBottom = listOf(147f, 94f, 94f, 411f, 94f, 147f)
        val enRow4 = en.keys.takeLast(6)
        for (i in expectedBottom.indices) {
            assertEquals("RU bottom key $i width", expectedBottom[i], ruRow4[i].width, 1.5f)
            assertEquals("EN bottom key $i width", expectedBottom[i], enRow4[i].width, 1.5f)
            assertEquals("Bottom key $i left parity", ruRow4[i].left, enRow4[i].left, 0.5f)
            assertEquals("Bottom key $i right parity", ruRow4[i].right, enRow4[i].right, 0.5f)
        }
        assertEquals("Русский", RussianLanguagePack.displayName)
        assertEquals("English", EnglishLanguagePack.displayName)
    }

    @Test
    fun autocorrectRevertRequiresCursorFlushAgainstWord() {
        val state = LastAutoCorrection(
            originalTyped = "привкт",
            committedWord = "привет",
            trailingSeparator = " ",
            locale = "ru",
        )
        // 1st backspace when space sits between word and cursor deletes only the space
        val first = AutocorrectUndoTracker.resolveBackspace(state, "сказал привет ")
        assertTrue(first is BackspaceUndoAction.DeleteSeparatorOnly)
        val delSep = first as BackspaceUndoAction.DeleteSeparatorOnly
        assertEquals(1, delSep.separatorLength)
        assertEquals("", delSep.updatedState.trailingSeparator)

        // 2nd backspace when cursor is now flush against the corrected word reverts it
        val second = AutocorrectUndoTracker.resolveBackspace(delSep.updatedState, "сказал привет")
        assertTrue(second is BackspaceUndoAction.RevertWord)
        val revert = second as BackspaceUndoAction.RevertWord
        assertEquals(6, revert.committedLength)
        assertEquals("привкт", revert.originalTyped)

        // Unrelated cursor location does not revert
        assertEquals(BackspaceUndoAction.None, AutocorrectUndoTracker.resolveBackspace(state, "другой текст "))
    }

    @Test
    fun adjacentWordExtractorCapturesPrefixUpToFirstSpace() {
        val ctx = AdjacentWordExtractor.extract("как дела прив") { RussianLanguagePack.isWordChar(it) }
        assertEquals("прив", ctx.currentWordPrefix)
        assertEquals("дела", ctx.previousWord)

        val afterSpace = AdjacentWordExtractor.extract("привет ") { RussianLanguagePack.isWordChar(it) }
        assertEquals("", afterSpace.currentWordPrefix)
        assertEquals("привет", afterSpace.previousWord)
        assertNull(AdjacentWordExtractor.extract("привет. ") { RussianLanguagePack.isWordChar(it) }.previousWord)
        assertNull(AdjacentWordExtractor.extract("это… ", RussianLanguagePack::isWordChar).previousWord)
        for (text in listOf("@privatealias ", "hello@example.com ", "user_name ", "https://site.test/path next")) {
            assertNull(AdjacentWordExtractor.extract(text, EnglishLanguagePack::isWordChar).previousWord)
        }
        assertEquals("word", AdjacentWordExtractor.extract("word, ", EnglishLanguagePack::isWordChar).previousWord)
    }

    @Test
    fun neverSuggestsOrAutocorrectsWithSpacesAndProtectsRow3BottomEdge() {
        val geom = ruGeometry()
        val ruDict = AospBinaryDict.fromFile(assetFile("main_ru.dict"), fallbackLocale = "ru")
        val personal = PersonalDictionary()
        val profile = AdaptiveTouchProfile()

        val touches = "привт".map { tapFor(geom, it) }
        val res = decoder.decode(
            touches = touches,
            literalWord = "привт",
            locale = "ru",
            geometry = geom,
            adaptiveProfile = profile,
            dictionary = ruDict,
            personalDictionary = personal,
            previousWord = null,
            mode = AutocorrectMode.ABYSS,
        )
        assertTrue(res.suggestions.none { it.word.any { ch -> ch.isWhitespace() } })
        assertTrue(res.autocorrectWord?.any { it.isWhitespace() } != true)

        // Touching the gap right beneath Row-3 'м' above Space must resolve to a letter, never Space
        val mKey = geom.keyForChar('м')!!
        val gapY = mKey.bottom + 6f
        val resolved = geom.findKeyAt(mKey.centerX, gapY)
        assertEquals("м", resolved?.spec?.output)
    }

    @Test
    fun enforcesStrictLengthWindowAndPrioritizesPhysicalNeighborKeysOverFrequency() {
        val geom = ruGeometry()
        val profile = AdaptiveTouchProfile()
        val personal = PersonalDictionary()

        // 1. Strict -2..+2 length corridor: 4-letter "клав" must never suggest 10-letter "клавиатура"
        val ruDict = AospBinaryDict.fromFile(assetFile("main_ru.dict"), fallbackLocale = "ru")
        val shortRes = decoder.decode(
            touches = "клав".map { tapFor(geom, it) },
            literalWord = "клав",
            locale = "ru",
            geometry = geom,
            adaptiveProfile = profile,
            dictionary = ruDict,
            personalDictionary = personal,
            previousWord = null,
            mode = AutocorrectMode.ABYSS,
        )
        assertTrue(
            "Every suggestion must stay within -2..+2 length of 'клав': ${shortRes.suggestions.map { it.word }}",
            shortRes.suggestions.all { it.word.length in 2..6 },
        )

        // 2. Neighbor key priority beats far-key higher-frequency word:
        // On RU layout, 'к' is right next to 'е', while 'э' is on the far right edge.
        // Typed "привкт": "привет" (neighbor 'е'->'к', freq 90) MUST beat "привэт" (far 'э'->'к', freq 255).
        val customDict = TextWordlistDict.parse(
            ByteArrayInputStream("привет 90\nпривэт 255\n".toByteArray()),
            locale = "ru",
        )
        val neighborRes = decoder.decode(
            touches = "привкт".map { tapFor(geom, it) },
            literalWord = "привкт",
            locale = "ru",
            geometry = geom,
            adaptiveProfile = profile,
            dictionary = customDict,
            personalDictionary = personal,
            previousWord = null,
            mode = AutocorrectMode.ABYSS,
        )
        assertEquals("привет", neighborRes.autocorrectWord)
        assertEquals("привет", neighborRes.suggestions.first().word)
    }

    @Test
    fun keepsTheEndingAfterASingleNeighborMiss() {
        val dictionary = AospBinaryDict.fromFile(assetFile("main_ru.dict"), fallbackLocale = "ru")
        val geometry = ruGeometry()
        val personal = PersonalDictionary()
        fun corrected(word: String, offset: Float = 0f) = decoder.decode(
            touches = word.mapIndexed { index, ch ->
                tapFor(geometry, ch, dyRatio = if (index == 0) offset else 0f)
            },
            literalWord = word,
            locale = "ru",
            geometry = geometry,
            adaptiveProfile = AdaptiveTouchProfile(),
            dictionary = dictionary,
            personalDictionary = personal,
            previousWord = null,
            suggestions = false, trailingSeparator = " ",
        ).autocorrectWord

        assertEquals("запускай", corrected("жапускай"))
        assertEquals("Запускай", corrected("Жапускай", offset = 0.15f))
        assertEquals("запусти", corrected("жапусти"))
        assertEquals("запускайте", corrected("жапускайте"))
        assertEquals("запускаю", corrected("жапускаю"))
        assertNull(corrected("запускай"))
        personal.addExplicit("жапускай", "ru")
        assertNull(corrected("жапускай"))
    }

    @Test
    fun rareRussianWordsRemainEligibleAfterAConfidentTypo() {
        val ru = AospBinaryDict.fromFile(assetFile("main_ru.dict"), "ru")
        val geom = ruGeometry()
        val personal = PersonalDictionary()
        val profile = AdaptiveTouchProfile()
        fun predict(
            word: String, drift: Float = 0f, prefix: Int = 0, edited: Boolean = false, suggestions: Boolean = false,
        ): TypingPredictions {
            val taps = word.mapIndexed { i, ch ->
                tapFor(geom, ch, if (i == 4 && i >= prefix) drift else 0f).copy(synthetic = i < prefix)
            }
            return decoder.decode(taps, word, "ru", geom, profile, ru, personal, "давай",
                suggestions = suggestions, editedWord = edited)
        }

        val typo = "додедывай"
        val word = "доделывай"
        for (prefix in typo.indices) {
            for (drift in listOf(0f, -0.4f, 0.4f)) {
                assertEquals("$prefix at $drift", word, predict(typo, drift, prefix).autocorrectWord)
            }
        }
        val capitalized = predict("Додедывай", suggestions = true)
        assertEquals("Доделывай", capitalized.autocorrectWord)
        assertEquals("Доделывай", capitalized.suggestions.first().word)
        assertEquals(word, predict(typo, prefix = typo.length, edited = true).autocorrectWord)
        assertNull(predict(typo, prefix = typo.length).autocorrectWord)
        assertNull(predict(word).autocorrectWord)
        assertEquals("доделай", predict("додедай").autocorrectWord)
        assertEquals("переделывай", predict("передедывай").autocorrectWord)
        personal.addExplicit(typo, "ru")
        assertNull(predict(typo).autocorrectWord)
        personal.clearAll()
        personal.removeOrBlock(word, "ru")
        assertNull(predict(typo).autocorrectWord)
    }

    @Test
    fun frequencyRanksCloseSpellingsWithoutRejectingTheOnlyOne() {
        val geometry = ruGeometry()
        fun correct(input: String, vararg entries: Pair<String, Int>): String? {
            val dictionary = TextWordlistDict.fromFrequencies(mapOf(*entries), "ru", "test")
            return decoder.decode(input.map { tapFor(geometry, it) }, input, "ru", geometry,
                AdaptiveTouchProfile(), dictionary, PersonalDictionary(), null, suggestions = false).autocorrectWord
        }
        assertEquals("дом", correct("щом", "дом" to 1))
        assertEquals("мыло", correct("мвло", "мало" to 1, "мыло" to 8))
        assertEquals("мало", correct("мвло", "мало" to 8, "мыло" to 1))
        assertNull(correct("мвло", "мало" to 1, "мыло" to 1))
        assertNull(correct("мвло", "мало" to 7, "мыло" to 8))
        assertNull(correct("щом", "Дом" to 1))
        assertNull(correct("щом", "том" to 1))
        assertNull(correct("ЩОМ", "дом" to 1))
        assertEquals("доделывай", correct("додлывай", "доделывай" to 1))
        assertEquals("доделывай", correct("доедлывай", "доделывай" to 1))
        assertEquals("доделывай", correct("доделлывай", "доделывай" to 1))
    }

    @Test
    fun weighsRussianWordContextAndNeighborTouchesWithoutReplacingEveryKnownWord() {
        val dictionary = AospBinaryDict.fromFile(assetFile("main_ru.dict"), fallbackLocale = "ru")
        val geometry = ruGeometry()
        val personal = PersonalDictionary()
        fun corrected(word: String, previous: String? = null, dx: Float = 0f, dy: Float = 0f): String? {
            val taps = word.map { ch ->
                val key = ch.lowercaseChar()
                tapFor(geometry, key, if (key == 'д') dx else 0f, if (key == 'р') dy else 0f)
                    .also { assertEquals(key, it.literalChar) }
            }
            return decoder.decode(
                taps, word, "ru", geometry, AdaptiveTouchProfile(), dictionary, personal, previous,
                suggestions = false, trailingSeparator = " ",
            ).autocorrectWord
        }

        assertEquals("Нужно", corrected("Нудно"))
        assertEquals("Нам", corrected("Рам"))
        assertEquals("нужно", corrected("нудно"))
        assertEquals("нам", corrected("рам"))
        assertEquals("Нам", corrected("Рам", dy = 0.1f))
        for (previous in listOf("мне", "Нам", "Тебе", "Вам")) {
            assertEquals(previous, "нужно", corrected("нудно", previous))
        }
        for (previous in listOf("к", "Помогите", "помоги", "Зачем", "расскажи")) {
            assertEquals(previous, "нам", corrected("рам", previous))
        }
        assertEquals("воду", corrected("вожу", "пить"))
        assertNull(corrected("вожу", "я"))

        assertEquals("нужно", corrected("нудно", "сейчас", dx = 0.55f))
        assertEquals("нам", corrected("рам", "он", dy = -0.59f))
        assertNull(corrected("рам", dy = 0.35f))
        assertNull(corrected("нудно", "мне", dx = -0.35f))

        for (previous in listOf("это", "очень", "было")) assertNull(corrected("нудно", previous))
        for (previous in listOf("оконных", "покраска", "много")) assertNull(corrected("рам", previous))
        for (word in listOf("нужно", "Нам", "РАМ", "НУДНО", "РаМ", "патч", "сало", "мам", "топ")) {
            assertNull(word, corrected(word))
        }
        personal.recordBigram("мне", "нудно", "ru")
        assertEquals("нужно", corrected("нудно", "Мне"))
        personal.recordBigram("мне", "нудно", "ru")
        assertNull(corrected("нудно", "Мне"))

        personal.addExplicit("рам", "ru")
        assertNull(corrected("Рам", "Помогите"))
        personal.removeOrBlock("нужно", "ru")
        assertNull(corrected("нудно", "мне"))
    }

    @Test
    fun russianArchaismsYieldOnlyToClearModernNeighbors() {
        val ru = AospBinaryDict.fromFile(assetFile("main_ru.dict"), "ru")
        val geom = ruGeometry()
        val personal = PersonalDictionary()
        fun predict(word: String, previous: String? = null, show: Boolean = false) =
            decoder.decode(word.map { tapFor(geom, it) }, word, "ru", geom, AdaptiveTouchProfile(), ru,
                personal, previous, suggestions = show, trailingSeparator = " ")

        assertEquals(1, ru.lookupFrequency("посему"))
        assertEquals(1, ru.lookupFrequency("Посему"))
        assertEquals(1, ru.lookupFrequency("владычество"))
        assertEquals(1, ru.lookupFrequency("владычества"))
        for (word in listOf("живот", "стол", "град", "ей", "братья", "перьями", "почему")) {
            assertTrue(word, ru.lookupFrequency(word) > 1)
        }
        assertEquals("почему", predict("посему", "обычных").autocorrectWord)
        assertEquals("Почему", predict("Посему").autocorrectWord)
        assertEquals("почему", predict("посему", show = true).suggestions.first().word)
        assertNull(predict("почему").autocorrectWord)
        assertNull(predict("ПОСЕМУ").autocorrectWord)
        assertNull(predict("днесь").autocorrectWord)
        assertNull(predict("чреда").autocorrectWord) // вреда (114) and среда (115) compete
        assertNull(predict("повелению").autocorrectWord) // поведению has weight 99
        assertEquals("ведению", predict("велению").autocorrectWord) // weight 100

        personal.removeOrBlock("почему", "ru")
        assertNull(predict("посему").autocorrectWord)
        personal.addExplicit("почему", "ru")
        assertEquals("почему", predict("посему").autocorrectWord)
        personal.addExplicit("посему", "ru")
        assertNull(predict("посему").autocorrectWord)
        assertNull(predict("Посему", show = true).autocorrectWord)
    }

    @Test
    fun prefersOnoInPhrasesAndNearTheSharedKeyEdgeButPreservesInterjections() {
        val ru = AospBinaryDict.fromFile(assetFile("main_ru.dict"), "ru")
        val geom = ruGeometry()
        val personal = PersonalDictionary()
        fun correct(word: String, previous: String? = null, offset: Float = 0f, separator: String = " ",
                    synthetic: Boolean = false, suggestions: Boolean = false): String? {
            val taps = word.mapIndexed { i, ch ->
                tapFor(geom, ch, if (i == 1) offset else 0f).copy(synthetic = synthetic)
            }
            return decoder.decode(taps, word, "ru", geom, AdaptiveTouchProfile(), ru, personal, previous,
                suggestions = suggestions, trailingSeparator = separator).autocorrectWord
        }
        for (previous in listOf("Вот", "где", "если", "как", "почему")) {
            assertEquals(previous, "оно", correct("ого", previous))
            assertEquals("Оно", correct("Ого", previous, suggestions = true))
        }
        assertEquals("оно", correct("ого", offset = -0.36f))
        assertEquals("оно", correct("огно"))
        assertNull(correct("ого"))
        assertNull(correct("Ого", offset = -0.1f))
        assertNull(correct("ого", offset = 0.4f))
        assertNull(correct("ого", offset = -0.36f, synthetic = true))
        for (mark in listOf("!", "?", "…", ",", ")")) assertNull(correct("Ого", "вот", -0.36f, mark))
        assertNull(correct("оно", offset = 0.45f))
        assertNull(correct("ОГО", "вот"))
        personal.recordBigram("вот", "ого", "ru")
        assertEquals("оно", correct("ого", "вот"))
        personal.recordBigram("вот", "ого", "ru")
        assertNull(correct("ого", "вот"))
        personal.addExplicit("ого", "ru")
        assertNull(correct("ого", "если", -0.36f))
        personal.removeOrBlock("оно", "ru")
        assertNull(correct("ого", "как"))
    }

    @Test
    fun twoLetterTyposPreferViableTwoLetterCorrectionsBeforeLongerCompletions() {
        for ((locale, typo, short, long) in listOf(
            listOf("ru", "дл", "до", "для"),
            listOf("en", "yo", "to", "you"),
        )) {
            val geom = if (locale == "ru") ruGeometry() else enGeometry()
            val taps = typo.map { tapFor(geom, it) }
            val personal = PersonalDictionary()
            fun predict(frequency: Int, suggestions: Boolean = true) = decoder.decode(
                taps, typo, locale, geom, AdaptiveTouchProfile(),
                TextWordlistDict.fromFrequencies(mapOf(short to frequency, long to 255), locale, "test"),
                personal, null, suggestions = suggestions, trailingSeparator = " ",
            )
            val result = predict(120)
            assertEquals(short, result.autocorrectWord)
            assertEquals(short, result.suggestions.first().word)
            assertTrue(result.suggestions.any { it.word == long && it.score > result.suggestions.first().score })
            assertEquals(short, predict(120, suggestions = false).autocorrectWord)
            assertEquals(long, predict(1).autocorrectWord)
            personal.removeOrBlock(short, locale)
            assertEquals(long, predict(120).autocorrectWord)
            personal.addExplicit(typo, locale)
            assertNull(predict(120).autocorrectWord)
        }
    }

    @Test
    fun russianAbbreviationsHaveNoDictionaryPriorityWithoutAnImmediatePeriod() {
        val ru = AospBinaryDict.fromFile(assetFile("main_ru.dict"), "ru")
        val geom = ruGeometry()
        val personal = PersonalDictionary()
        fun correct(word: String, separator: String, suggestions: Boolean = false) = decoder.decode(
            word.map { tapFor(geom, it) }, word, "ru", geom, AdaptiveTouchProfile(), ru, personal, null,
            suggestions = suggestions, trailingSeparator = separator,
        ).autocorrectWord

        for ((word, expected) in mapOf("пр" to "по", "пл" to "по", "Пр" to "По", "Пл" to "По",
            "пт" to "по", "др" to "до", "ст" to "со")) {
            for (separator in listOf(" ", ",", "!", "", " .")) {
                assertEquals("$word/$separator", expected, correct(word, separator))
                assertEquals(expected, correct(word, separator, suggestions = true))
            }
            for (separator in listOf(".", ". ", ".,", "...")) {
                assertNull("$word/$separator", correct(word, separator))
            }
        }
        assertEquals("по", correct("пг", " "))
        for (word in listOf("пр", "пл", "пт")) {
            for (shift in listOf(-0.3f, 0.3f)) {
                val taps = word.map { tapFor(geom, it, shift, shift) }
                assertEquals(word, "по", decoder.decode(taps, word, "ru", geom, AdaptiveTouchProfile(), ru,
                    personal, null, suggestions = false, trailingSeparator = " ").autocorrectWord)
            }
        }
        assertEquals("до", correct("дл", " "))
        assertEquals("что", correct("чт", " "))
        assertNull(correct("чт", ". "))
        for (word in listOf("по", "на", "им", "рис", "ПР", "ПЛ", "ул", "стр")) {
            assertNull(word, correct(word, " "))
        }
        personal.addExplicit("пр", "ru")
        assertNull(correct("пр", " "))
        assertNull(correct("Пр", " ", suggestions = true))
        personal.removeOrBlock("по", "ru")
        assertNull(correct("пл", " "))
    }

    @Test
    fun measurementContextUsesTheNearestNonSpaceBeforeTheWholeWord() {
        for (prefix in listOf("10", "10 ", "площадь 12,5  ", "10\u00a0", "10\u202f", "10   ")) {
            for (restored in listOf("", "г", "га")) {
                assertTrue(prefix + restored, TokenGuard.followsNumber(prefix + restored, restored.length))
            }
        }
        for (before in listOf("", " ", "иду ", "5 лет ", "5,  ", "1. ", "1\n ", "1\r  ", "1 — ")) {
            assertTrue(before, !TokenGuard.followsNumber(before))
        }
    }

    @Test
    fun unitSymbolsNeedANumberAndDoNotDisplaceOrdinaryWords() {
        val geom = ruGeometry()
        val ru = AospBinaryDict.fromFile(assetFile("main_ru.dict"), "ru")
        val personal = PersonalDictionary()
        fun predict(word: String, before: String, separator: String = " ", suggestions: Boolean = false) =
            decoder.decode(word.map { tapFor(geom, it) }, word, "ru", geom, AdaptiveTouchProfile(), ru,
                personal, AdjacentWordExtractor.extract(before, RussianLanguagePack::isWordChar).previousWord,
                suggestions = suggestions, trailingSeparator = separator, followsNumber = TokenGuard.followsNumber(before))

        for (before in listOf("", "иду ", "смотрю  ", "5 лет ", "5, ", "5\n")) {
            assertEquals(before, "на", predict("га", before).autocorrectWord)
            assertEquals(before, "На", predict("Га", before, ".", suggestions = true).autocorrectWord)
        }
        for (symbol in listOf("га", "кг", "см", "мм", "км", "мл", "мг", "мин", "сек", "мс", "шт", "кВт", "Гц", "Мбит")) {
            for (before in listOf("10", "10 ", "12,5  ", "10\u00a0")) {
                assertNull(before + symbol, predict(symbol, before).autocorrectWord)
                assertNull(before + symbol, predict(symbol, before, ". ", suggestions = true).autocorrectWord)
            }
        }
        assertEquals("ко", predict("кг", "").autocorrectWord)
        assertNull(predict("на", "").autocorrectWord)
        assertNull(predict("ГА", "").autocorrectWord)
        personal.addExplicit("га", "ru")
        assertNull(predict("га", "иду ").autocorrectWord)
    }

    @Test
    fun aUnitCannotWinAsACorrectionOutsideANumericContext() {
        for ((lang, typo, unit) in listOf(listOf("ru", "гп", "га"), listOf("en", "kh", "kg"))) {
            val geom = if (lang == "ru") ruGeometry() else enGeometry()
            val dict = TextWordlistDict.fromFrequencies(mapOf(unit to 255), lang, "test")
            fun predict(numeric: Boolean) = decoder.decode(typo.map { tapFor(geom, it) }, typo, lang,
                geom, AdaptiveTouchProfile(), dict, PersonalDictionary(), null, followsNumber = numeric)
            val outside = predict(false)
            assertNull(outside.autocorrectWord)
            assertTrue(outside.suggestions.none { it.word == unit })
            assertEquals(unit, predict(true).autocorrectWord)
        }
    }

    @Test
    fun undottedAbbreviationsCannotWinAsCorrectionTargets() {
        val geom = ruGeometry()
        val personal = PersonalDictionary()
        val dict = TextWordlistDict.fromFrequencies(mapOf("пр" to 255, "по" to 192), "ru", "test")
        fun predict() = decoder.decode("пп".map { tapFor(geom, it) }, "пп", "ru", geom,
            AdaptiveTouchProfile(), dict, personal, null, trailingSeparator = " ")
        assertTrue(predict().suggestions.none { it.word == "пр" })
        personal.addExplicit("пр", "ru")
        assertEquals("пр", predict().autocorrectWord)
    }

    @Test
    fun correctsRareRussianParticleDeToZheWithoutBreakingCommonShortWords() {
        val ruDict = AospBinaryDict.fromFile(assetFile("main_ru.dict"), fallbackLocale = "ru")
        val geom = ruGeometry()
        val profile = AdaptiveTouchProfile()
        val personal = PersonalDictionary()

        // Rare "де" (freq=30) must correct to adjacent ultra-common "же" (freq=176)
        val deRes = decoder.decode(
            touches = "де".map { tapFor(geom, it) },
            literalWord = "де",
            locale = "ru",
            geometry = geom,
            adaptiveProfile = profile,
            dictionary = ruDict,
            personalDictionary = personal,
            previousWord = null,
            mode = AutocorrectMode.ABYSS,
            suggestions = false, trailingSeparator = " ",
        )
        assertEquals("же", deRes.autocorrectWord)

        // Common 2-letter Russian words must never be overwritten
        for (common in listOf("да", "не", "на", "по", "за", "то", "же")) {
            val res = decoder.decode(
                touches = common.map { tapFor(geom, it) },
                literalWord = common,
                locale = "ru",
                geometry = geom,
                adaptiveProfile = profile,
                dictionary = ruDict,
                personalDictionary = personal,
                previousWord = null,
                mode = AutocorrectMode.ABYSS,
                suggestions = false, trailingSeparator = " ",
            )
            assertNull("Common word '$common' should not be replaced (got ${res.autocorrectWord})", res.autocorrectWord)
        }

        // Once explicitly saved in personal dictionary, "де" is respected and not replaced
        personal.addExplicit("де", "ru")
        val savedRes = decoder.decode(
            touches = "де".map { tapFor(geom, it) },
            literalWord = "де",
            locale = "ru",
            geometry = geom,
            adaptiveProfile = profile,
            dictionary = ruDict,
            personalDictionary = personal,
            previousWord = null,
            mode = AutocorrectMode.ABYSS,
            suggestions = false, trailingSeparator = " ",
        )
        assertNull(savedRes.autocorrectWord)
    }

    @Test
    fun autoCapsTriggersAtFieldStartAndAfterSentenceEndingSpaceRegardlessOfHowCursorArrived() {
        assertTrue(AutoCapsResolver.shouldCapitalize(""))
        assertTrue(AutoCapsResolver.shouldCapitalize("   "))
        assertTrue(AutoCapsResolver.shouldCapitalize("Привет. "))
        assertTrue(AutoCapsResolver.shouldCapitalize("Привет.  "))
        assertTrue(AutoCapsResolver.shouldCapitalize("Привет! "))
        assertTrue(AutoCapsResolver.shouldCapitalize("Привет? "))
        assertTrue(AutoCapsResolver.shouldCapitalize("Привет\n"))
        assertTrue(AutoCapsResolver.shouldCapitalize("Привет\n "))

        assertTrue(!AutoCapsResolver.shouldCapitalize("Привет."))
        assertTrue(!AutoCapsResolver.shouldCapitalize("Привет "))
        assertTrue(!AutoCapsResolver.shouldCapitalize("Прив"))
        assertTrue(!AutoCapsResolver.shouldCapitalize("Привет, "))
    }

    @Test
    fun recoversOmissionsHyphensDoubleNeighborMissesAndAcronymCollisions() {
        val ruDict = AospBinaryDict.fromFile(assetFile("main_ru.dict"), fallbackLocale = "ru")
        val enDict = AospBinaryDict.fromFile(assetFile("main_en.dict"), fallbackLocale = "en")
        val ruGeom = ruGeometry()
        val enGeom = enGeometry()
        val profile = AdaptiveTouchProfile()
        val personal = PersonalDictionary()

        fun decodeRu(word: String, dxJitter: Float = 0f): String? {
            val touches = word.mapIndexed { idx, ch ->
                tapFor(ruGeom, ch, dxRatio = if (idx % 2 == 0) dxJitter else -dxJitter)
            }
            return decoder.decode(
                touches = touches,
                literalWord = word,
                locale = "ru",
                geometry = ruGeom,
                adaptiveProfile = profile,
                dictionary = ruDict,
                personalDictionary = personal,
                previousWord = null,
                mode = AutocorrectMode.ABYSS,
                suggestions = false, trailingSeparator = " ",
            ).autocorrectWord
        }

        // Omissions even with natural human thumb jitter & trailing soft-sign completions without rare-word hijacking
        assertEquals("Привет", decodeRu("Привт", dxJitter = 0.22f))
        assertEquals("привет", decodeRu("првет"))
        assertEquals("постоянно", decodeRu("постояно", dxJitter = 0.20f))
        assertEquals("Теперь", decodeRu("Тепео"))
        assertEquals("Теперь", decodeRu("Тепеп"))
        assertEquals("теперь", decodeRu("тепер"))
        assertEquals("очень", decodeRu("очен"))
        assertEquals("делать", decodeRu("делат"))

        // Known lowercase word "скрой" must never be hijacked by proper noun "Сарой" even with slight drift toward 'а'
        val skroyTouches = listOf(
            tapFor(ruGeom, 'с'),
            tapFor(ruGeom, 'к', dyRatio = 0.35f),
            tapFor(ruGeom, 'р'),
            tapFor(ruGeom, 'о'),
            tapFor(ruGeom, 'й'),
        )
        val skroyRes = decoder.decode(
            touches = skroyTouches,
            literalWord = "скрой",
            locale = "ru",
            geometry = ruGeom,
            adaptiveProfile = profile,
            dictionary = ruDict,
            personalDictionary = personal,
            previousWord = null,
            mode = AutocorrectMode.ABYSS,
            suggestions = false, trailingSeparator = " ",
        )
        assertNull("Valid word 'скрой' must not be replaced by proper noun (got ${skroyRes.autocorrectWord})", skroyRes.autocorrectWord)
        assertEquals(0, ruDict.lookupFrequency("сарой"))
        assertTrue(ruDict.lookupFrequency("Сарой") > 0)

        // Hyphenated words & neighbor miss + missing hyphen ("Чттто" -> "Что-то")
        assertEquals("что-то", decodeRu("чтото"))
        assertEquals("Что-то", decodeRu("Чттто"))
        assertEquals("кто-то", decodeRu("ктото"))
        assertEquals("из-за", decodeRu("изза"))

        // Longer Russian words with two adjacent-key misses
        assertEquals("исправляет", decodeRu("испрачлчет"))
        assertEquals("исправления", decodeRu("испраяленич"))

        // Rare ALL-CAPS acronym ("КПК") must not block lowercase typo ("кпк" -> "как"), while explicit "КПК" stays intact
        assertEquals("как", decodeRu("кпк"))
        assertEquals("Как", decodeRu("Кпк"))
        assertNull(decodeRu("КПК"))

        // Adjacent neighbor typo "асе" -> "все" (legacy corpus slang must not block everyday "все"),
        // while normal everyday words like "гад" stay untouched.
        assertEquals("все", decodeRu("асе"))
        assertEquals("Все", decodeRu("Асе"))
        assertNull(decodeRu("гад"))

        // Genuine non-dictionary words must stay untouched
        assertNull(decodeRu("фывапрол"))
        assertNull(decodeRu("анжиклава"))

        // English contraction apostrophe recovery ("dont" -> "don't")
        val enRes = decoder.decode(
            touches = "dont".map { tapFor(enGeom, it) },
            literalWord = "dont",
            locale = "en",
            geometry = enGeom,
            adaptiveProfile = profile,
            dictionary = enDict,
            personalDictionary = personal,
            previousWord = null,
            mode = AutocorrectMode.ABYSS,
            suggestions = false, trailingSeparator = " ",
        )
        assertEquals("don't", enRes.autocorrectWord)
    }

    @Test
    fun recoversNeighborMissesAndInternalOmissionsWithTouchDrift() {
        val ru = AospBinaryDict.fromFile(assetFile("main_ru.dict"), "ru")
        val geom = ruGeometry()
        val personal = PersonalDictionary()
        fun correct(word: String, drift: Float = 0f) = decoder.decode(
            word.map { tapFor(geom, it, drift, drift / 2) }, word, "ru", geom,
            AdaptiveTouchProfile(), ru, personal, null, suggestions = false,
        ).autocorrectWord

        for ((typo, expected) in mapOf(
            "Кпк" to "Как", "кпк" to "как", "мтоящей" to "стоящей",
            "промахмваюсь" to "промахиваюсь", "лвсще" to "лучше", "лучшк" to "лучше",
            "уведмления" to "уведомления", "ппопущнные" to "пропущенные",
        )) {
            for (drift in listOf(0f, -0.23f, 0.22f, 0.38f, -0.40f)) {
                assertEquals("$typo at $drift", expected, correct(typo, drift))
            }
        }
        assertEquals("Уведомления", correct("Уведмления"))
        for (word in listOf("уведомления", "пропущенные")) {
            for (i in 1 until word.lastIndex) {
                val typo = word.removeRange(i, i + 1)
                assertEquals(typo, word, correct(typo))
            }
        }
        // A high tap on д used to favor "ущемления" over a single missing о.
        val taps = "уведмления".map { ch -> tapFor(geom, ch, dyRatio = if (ch == 'д') -0.3f else 0f) }
        assertEquals("уведомления", decoder.decode(taps, "уведмления", "ru", geom,
            AdaptiveTouchProfile(), ru, personal, null, suggestions = false, trailingSeparator = " ").autocorrectWord)
        for (word in listOf("КПК", "стоящей", "листе", "промахиваясь", "лучше", "уведомления", "пропущенные")) {
            assertNull(word, correct(word))
        }
        personal.addExplicit("ппопущнные", "ru")
        assertNull(correct("ппопущнные"))
        personal.removeOrBlock("уведомления", "ru")
        assertNull(correct("уведмления"))
        personal.removeOrBlock("лучше", "ru")
        assertNull(correct("лвсще"))
    }

    @Test
    fun combinesAnInternalOmissionWithNeighborMissesFromFiveTypedLetters() {
        val ru = AospBinaryDict.fromFile(assetFile("main_ru.dict"), "ru")
        val geom = ruGeometry()
        val personal = PersonalDictionary()
        fun correct(word: String, drift: Float = 0f) = decoder.decode(
            word.map { tapFor(geom, it, drift, drift / 2) }, word, "ru", geom,
            AdaptiveTouchProfile(), ru, personal, null, suggestions = false,
        ).autocorrectWord

        for ((typo, expected) in mapOf(
            "отмумтвие" to "отсутствие", "Отмумтвия" to "Отсутствия", "отмумтвует" to "отсутствует",
            "примумтвие" to "присутствие", "мобмвенность" to "собственность", "яббуо" to "яблоко",
        )) {
            for (drift in listOf(0f, -0.23f, 0.22f)) {
                assertEquals("$typo at $drift", expected, correct(typo, drift))
            }
        }
        assertNull(correct("рйгг")) // Four taps, even though район fits.
        assertNull(correct("рчгач")) // ручная and речная
        assertNull(correct("помледмвие")) // последствие and the much rarer последившие
        assertNull(correct("отсутствие"))
        personal.addExplicit("отмумтвие", "ru")
        assertNull(correct("отмумтвие"))
        personal.removeOrBlock("присутствие", "ru")
        assertNull(correct("примумтвие"))
    }

    @Test
    fun restoresTheMissingSoftSignAfterAMissedVerbEndingKey() {
        val ru = AospBinaryDict.fromFile(assetFile("main_ru.dict"), "ru")
        val geom = ruGeometry()
        val personal = PersonalDictionary()
        fun correct(word: String, miss: Int, offset: Float, edited: Boolean = false): String? {
            val taps = word.mapIndexed { i, ch ->
                tapFor(geom, ch, if (i == miss) offset else 0f).copy(synthetic = edited)
            }
            return decoder.decode(taps, word, "ru", geom, AdaptiveTouchProfile(), ru, personal, null,
                suggestions = false, editedWord = edited, trailingSeparator = " ").autocorrectWord
        }
        for (offset in listOf(-0.45f, 0f, 0.4f)) {
            assertEquals("Думаешь", correct("Думакш", 4, offset))
            assertEquals("думаешь", correct("думакшь", 4, offset))
            assertEquals("работаешь", correct("работакш", 6, offset))
            assertEquals("читаешь", correct("читакш", 4, offset))
            assertEquals("исправляется", correct("испоавляется", 3, offset))
            assertEquals("обозначения", correct("оьозначения", 1, offset))
        }
        assertEquals("думаешь", correct("думакш", 4, 0f, edited = true))
        assertNull(correct("думка", 3, 0f))
        assertNull(correct("малыш", 3, 0f))
        personal.removeOrBlock("думаешь", "ru")
        assertTrue(correct("думакш", 4, -0.45f) != "думаешь")
        personal.addExplicit("думакш", "ru")
        assertNull(correct("думакш", 4, -0.45f))
    }

    @Test
    fun fiveLetterGuessesRequireAClearOmissionWinner() {
        val geom = ruGeometry()
        val taps = AbyssCorpus(geom, "ru").touches("гдаао")
        val personal = PersonalDictionary()
        fun predict(frequency: Int, rival: Int = 0, word: String = "гдаао", suggestions: Boolean = false): TypingPredictions {
            val entries = mutableMapOf("гада" to 100, "однако" to frequency)
            if (rival > 0) entries["гладко"] = rival
            return decoder.decode(taps, word, "ru", geom, AdaptiveTouchProfile(),
                TextWordlistDict.fromFrequencies(entries, "ru", "test"), personal, null, suggestions = suggestions)
        }

        assertEquals("гада", predict(99).autocorrectWord)
        assertNull(predict(100).autocorrectWord)
        assertNull(predict(149, suggestions = true).autocorrectWord)
        assertEquals("однако", predict(150).autocorrectWord)
        val capitalized = predict(150, word = "Гдаао", suggestions = true)
        assertEquals("Однако", capitalized.autocorrectWord)
        assertEquals("Однако", capitalized.suggestions.first().word)
        assertNull(predict(150, rival = 101).autocorrectWord)
        assertEquals("однако", predict(153, rival = 102).autocorrectWord)

        personal.removeOrBlock("однако", "ru")
        assertEquals("гада", predict(255).autocorrectWord)
        personal.addExplicit("Однако", "ru")
        assertEquals("Однако", predict(200).autocorrectWord)
        personal.addExplicit("Гладко", "ru")
        assertNull(predict(200).autocorrectWord)
        personal.addExplicit("Гада", "ru")
        assertEquals("Гада", predict(200).autocorrectWord)
        personal.addExplicit("гдаао", "ru")
        assertNull(predict(200).autocorrectWord)
    }

    @Test
    fun fiveLetterReviewPreservesSimpleEditsAndRejectsAmbiguousGuesses() {
        val geom = ruGeometry()
        val corpus = AbyssCorpus(geom, "ru")
        val ru = AospBinaryDict.fromFile(assetFile("main_ru.dict"), "ru")
        fun correct(word: String, dictionary: TrieDictionary = ru) =
            decoder.decode(corpus.touches(word), word, "ru", geom, AdaptiveTouchProfile(),
                dictionary, PersonalDictionary(), null, suggestions = false).autocorrectWord

        assertEquals("первый", correct("пеыыц"))
        assertEquals("облака", correct("ллакс"))
        assertNull(correct("мрлто")) // Previously replaced with молот.
        val choices = TextWordlistDict.fromFrequencies(mapOf("певцы" to 100, "первый" to 255), "ru", "test")
        assertEquals("певцы", correct("певыц", choices))
        assertEquals("певцы", correct("пеыцы", choices))
        val repeat = TextWordlistDict.fromFrequencies(mapOf("лакс" to 100, "облака" to 255), "ru", "test")
        assertEquals("лакс", correct("ллакс", repeat))
    }

    @Test
    fun mixedMissesRequireOneSpellingAcrossBothDictionaries() {
        val geom = ruGeometry()
        val personal = PersonalDictionary()
        fun correct(vararg entries: Pair<String, Int>): String? {
            val word = "рчгач"
            val dict = TextWordlistDict.fromFrequencies(entries.toMap(), "ru", "test")
            return decoder.decode(word.map { tapFor(geom, it) }, word, "ru", geom,
                AdaptiveTouchProfile(), dict, personal, null, suggestions = false, trailingSeparator = " ").autocorrectWord
        }
        assertEquals("речная", correct("речная" to 150))
        assertNull(correct("речная" to 150, "ручная" to 1))
        personal.addExplicit("Ручная", "ru")
        assertNull(correct("речная" to 150))
        assertEquals("Ручная", correct("ручная" to 125))
        assertEquals("Ручная", correct())
    }

    @Test
    fun resumedTypingCorrectsTheWholeWordAtEveryPrefixLength() {
        val ru = AospBinaryDict.fromFile(assetFile("main_ru.dict"), "ru")
        val geom = ruGeometry()
        val personal = PersonalDictionary()
        val profile = AdaptiveTouchProfile()
        fun correct(word: String, prefixLength: Int, suggestions: Boolean = false): String? {
            val taps = word.mapIndexed { i, ch -> tapFor(geom, ch).copy(synthetic = i < prefixLength) }
            return decoder.decode(taps, word, "ru", geom, profile, ru, personal, "Почему",
                suggestions = suggestions).autocorrectWord
        }

        for ((word, expected) in mapOf(
            "соотвечтвия" to "соответствия", "Соотвечтвия" to "Соответствия",
            "ппопущнные" to "пропущенные", "уведмления" to "уведомления",
            "промахмваюсь" to "промахиваюсь", "лвсще" to "лучше",
        )) {
            for (prefix in word.indices) {
                assertEquals("$word after $prefix restored letters", expected, correct(word, prefix))
            }
        }
        assertEquals("соответствия", correct("соотвечтвия", 8, suggestions = true))
        assertNull(correct("соответствия", 7))
        assertNull(correct("КПК", 2))
        personal.addExplicit("соотвечтвия", "ru")
        assertNull(correct("соотвечтвия", 7))
        personal.removeOrBlock("уведомления", "ru")
        assertNull(correct("уведмления", 6))
    }

    @Test
    fun deletingThenFinishingAnEditedWordNeedsNoFurtherLetterTap() {
        val pack = RussianLanguagePack
        val word = "соотвечтвия"
        val intro = "Почему "
        val end = intro.length + word.length
        val window = EditorWindow(intro + word, "", " дальше", end)
        val edit = requireNotNull(EditedWord.capture(window.before, window.after, end, pack))
        for (split in 0..word.length) {
            assertEquals(edit, EditedWord.capture(intro + word.take(split), word.drop(split) + window.after,
                intro.length + split, pack))
        }
        assertTrue(edit.matches(window, pack))
        val ru = AospBinaryDict.fromFile(assetFile("main_ru.dict"), "ru")
        val geom = ruGeometry()
        val personal = PersonalDictionary()
        val restored = word.map { tapFor(geom, it).copy(synthetic = true) }
        fun correct(edited: Boolean) = decoder.decode(restored, word, "ru", geom, AdaptiveTouchProfile(),
            ru, personal, "Почему", suggestions = false, editedWord = edited).autocorrectWord
        assertNull(correct(false))
        assertEquals("соответствия", correct(edit.matches(window, pack)))
        personal.addExplicit(word, "ru")
        assertNull(correct(true))
    }

    @Test
    fun editingDoesNotAuthorizeChangingOtherWordsOrPartsOfTokens() {
        val pack = RussianLanguagePack
        val word = "соотвечтвия"
        val before = "Почему $word"
        val window = EditorWindow(before, "", " дальше", before.length)
        val edit = requireNotNull(EditedWord.capture(before, window.after, window.start, pack))
        for (other in listOf(
            window.copy(start = window.start + 1), window.copy(selection = "выделено"),
            window.copy(before = before.dropLast(1) + "х"), window.copy(before = word),
            window.copy(before = "слово_$word"), window.copy(before = "словоx$word"),
            window.copy(after = "ми"), window.copy(after = "X"), window.copy(after = "123"),
            window.copy(after = "@example.com"),
        )) assertTrue(!edit.matches(other, pack))
        assertTrue(edit.matches(window.copy(after = ", дальше"), pack))
        assertTrue(!edit.matches(window, EnglishLanguagePack))
        assertNull(EditedWord.capture("X$word", "", word.length + 1, pack))
        assertNull(EditedWord.capture(word.take(3), word.drop(3) + "X", 3, pack))
        assertNull(EditedWord.capture(before, ".рф", window.start, pack))
        assertNull(EditedWord.capture(word, "", -1, pack))
        assertNull(EditedWord.capture("т", "", 1, pack))
        assertNull(EditedWord.capture("а".repeat(49), "", 49, pack))
    }

    @Test
    fun uncertainSpellingDoesNotOverrideCloserAlternativesOrRestoredText() {
        val geometry = ruGeometry()
        val dictionary = TextWordlistDict.fromFrequencies(mapOf("лучше" to 135, "лучще" to 1), "ru", "test")
        val original = "лвсще"
        val taps = original.map { tapFor(geometry, it) }
        val result = decoder.decode(taps, original, "ru", geometry, AdaptiveTouchProfile(), dictionary,
            PersonalDictionary(), null, suggestions = false, trailingSeparator = " ")
        assertNull(result.autocorrectWord)
        val restored = taps.map { it.copy(synthetic = true) }
        val ru = AospBinaryDict.fromFile(assetFile("main_ru.dict"), "ru")
        assertNull(decoder.decode(restored, original, "ru", geometry, AdaptiveTouchProfile(), ru,
            PersonalDictionary(), null, suggestions = false, trailingSeparator = " ").autocorrectWord)
    }

    @Test
    fun singleRussianLettersFollowOnlyClearEdgeTaps() {
        assertTrue(TokenGuard.allowsSingleLetter("слово ", ""))
        assertTrue(TokenGuard.allowsSingleLetter("5\n", ""))
        assertTrue(!TokenGuard.allowsSingleLetter("5 ", ""))
        assertTrue(!TokenGuard.allowsSingleLetter("строка", ""))
        assertTrue(!TokenGuard.allowsSingleLetter(" ", "конец"))
        val ru = AospBinaryDict.fromFile(assetFile("main_ru.dict"), "ru")
        val geometry = ruGeometry()
        val personal = PersonalDictionary()
        fun correct(tap: TouchSample, locale: String = "ru") = decoder.decode(
            listOf(tap), tap.literalChar.toString(), locale, geometry, AdaptiveTouchProfile(), ru,
            personal, null, suggestions = false,
        ).autocorrectWord

        data class Edge(val key: Char, val dx: Float, val dy: Float, val expected: String)
        for ((key, dx, dy, expected) in listOf(
            Edge('м', 0.4f, 0f, "и"),
            Edge('т', -0.4f, 0f, "и"),
            Edge('р', 0f, 0.44f, "и"),
            Edge('р', 0.4f, 0f, "о"),
            Edge('т', 0f, -0.44f, "о"),
            Edge('п', -0.4f, 0f, "а"),
            Edge('ч', -0.4f, 0f, "я"),
            Edge('п', 0f, -0.44f, "е"),
            Edge('ц', 0.4f, 0f, "у"),
        )) {
            val tap = tapFor(geometry, key, dx, dy)
            assertEquals(key, tap.literalChar)
            assertEquals(expected, correct(tap))
            assertEquals(expected.uppercase(), correct(tap.copy(literalChar = key.uppercaseChar())))
            assertNull(correct(tapFor(geometry, key)))
            assertNull(correct(tap.copy(synthetic = true)))
        }
        val miss = tapFor(geometry, 'т', -0.4f)
        assertNull(correct(miss, "en"))
        assertNull(correct(tapFor(geometry, 'р', 0.44f, 0.45f)))
        assertNull(correct(tapFor(geometry, 'т', -0.15f)))
        assertNull(correct(tapFor(geometry, 'т', 0.4f)))
        assertNull(correct(tapFor(geometry, 'к', 0.4f)))
        assertNull(correct(tapFor(geometry, 'в', 0.4f)))
        assertNull(correct(tapFor(geometry, 'с', dyRatio = -0.44f)))
        personal.addExplicit("т", "ru")
        assertNull(correct(miss))
        personal.removeOrBlock("и", "ru")
        assertNull(correct(tapFor(geometry, 'м', 0.4f)))
    }

    @Test
    fun autocorrectionWithoutSuggestionBarKeepsProtectedWordsAndFixesCommonMisses() {
        val ru = AospBinaryDict.fromFile(assetFile("main_ru.dict"), "ru")
        val en = AospBinaryDict.fromFile(assetFile("main_en.dict"), "en")
        fun correct(word: String, english: Boolean = false): String? {
            val geometry = if (english) enGeometry() else ruGeometry()
            val result = decoder.decode(word.map { tapFor(geometry, it) }, word,
                if (english) "en" else "ru", geometry, AdaptiveTouchProfile(), if (english) en else ru,
                PersonalDictionary(), null, suggestions = false)
            assertTrue(result.suggestions.isEmpty())
            return result.autocorrectWord
        }
        assertEquals("Привет", correct("Превет"))
        assertEquals("перезапустилась", correct("пеоезапусьилась"))
        assertEquals("единственное", correct("едиснтвенное"))
        assertEquals("Нам", correct("Рам"))
        assertEquals("Нужно", correct("Нудно"))
        assertNull(correct("ФСБ"))
        assertNull(correct("я".repeat(4096)))
        for (word in listOf("Anji", "APK", "café", "niño", "façade")) assertNull(correct(word, true))
    }

    @Test
    fun bracketsFinishMisspelledWordsAndUndoOneCharacterAtATime() {
        val ru = AospBinaryDict.fromFile(assetFile("main_ru.dict"), "ru")
        val geom = ruGeometry()
        val typo = "рормально"
        val word = "нормально"
        val taps = typo.map { tapFor(geom, it) }
        fun correct(separator: String, edited: Boolean = false) = decoder.decode(
            if (edited) taps.map { it.copy(synthetic = true) } else taps, typo, "ru", geom,
            AdaptiveTouchProfile(), ru, PersonalDictionary(), null, suggestions = false, editedWord = edited,
            trailingSeparator = separator,
        ).autocorrectWord
        for (bracket in "()[]{}<>") {
            assertTrue(TokenGuard.isPunctuation(bracket))
            assertEquals(word, correct(bracket.toString()))
            assertEquals(word, correct(bracket.toString(), edited = true))
        }
        for (ch in "2@#_/-") assertTrue(!TokenGuard.isPunctuation(ch))
        val first = LastAutoCorrection(typo, word, ")", "ru", word.length + 1)
        var state = requireNotNull(first.appendSeparator(")", word.length + 2)?.appendSeparator(" ", word.length + 3))
        for (tail in listOf(")) ", "))", ")")) {
            val action = AutocorrectUndoTracker.resolveBackspace(state, word + tail, word.length + tail.length)
                as BackspaceUndoAction.DeleteSeparatorOnly
            assertEquals(1, action.separatorLength)
            state = action.updatedState
        }
        val undo = AutocorrectUndoTracker.resolveBackspace(state, word, word.length) as BackspaceUndoAction.RevertWord
        assertEquals(typo, undo.originalTyped)
    }

    @Test
    fun undoRequiresOriginalPositionAndHandlesPunctuationPlusSpace() {
        val state = LastAutoCorrection("жапускай", "запускай", ". ", "ru", 10)
        assertEquals(BackspaceUndoAction.None, AutocorrectUndoTracker.resolveBackspace(state, "перезапускай. ", 14))
        val one = AutocorrectUndoTracker.resolveBackspace(state, "запускай. ", 10) as BackspaceUndoAction.DeleteSeparatorOnly
        val two = AutocorrectUndoTracker.resolveBackspace(one.updatedState, "запускай.", 9) as BackspaceUndoAction.DeleteSeparatorOnly
        assertTrue(AutocorrectUndoTracker.resolveBackspace(two.updatedState, "запускай", 8) is BackspaceUndoAction.RevertWord)
        val question = state.copy(trailingSeparator = "?", cursorEnd = 9)
        assertEquals("?! ", question.appendSeparator("!", 10)?.appendSeparator(" ", 11)?.trailingSeparator)
        assertNull(question.appendSeparator(" ", 25))
    }

    @Test
    fun addressFragmentsDiacriticsAndScreenRotation() {
        for (prefix in listOf("user@", "https://", "example.", "visit host.ru/", "v2", "#")) {
            assertTrue(TokenGuard.isAddress(prefix))
        }
        assertTrue(!TokenGuard.isAddress("Привет. "))
        for (ch in "@#_/:3") assertTrue(TokenGuard.startsAddress(ch))
        assertTrue(!TokenGuard.startsAddress('!'))
        assertTrue(TokenGuard.isAddressAtCursor("helo", "@example.test"))
        assertTrue(TokenGuard.isAddressAtCursor("ru", ".example"))
        assertTrue(!TokenGuard.isAddressAtCursor("phrase", ". next"))
        assertNull(SaveWordBanner.wordAtCursor("helo", ".test", EnglishLanguagePack, SaveWordTrigger.CURSOR))
        for (word in listOf("@privatealias", "helo@example.com", "ru.example", "a".repeat(49))) {
            assertNull(SaveWordBanner.wordAtCursor("$word ", "", EnglishLanguagePack, SaveWordTrigger.SPACE))
        }
        for (word in listOf("niño", "café", "façade")) {
            assertEquals(word, SaveWordBanner.wordAtCursor(word, "", EnglishLanguagePack, SaveWordTrigger.SPACE))
        }
        assertTrue(LayoutBuilder.gridHeight(2400, 1080) <= 540)
        assertEquals((1080 * LayoutBuilder.GRID_HEIGHT_RATIO).toInt(), LayoutBuilder.gridHeight(1080, 2400))
    }

    @Test
    fun reconstructedLettersNeverTrainTouchOffsets() {
        val geometry = ruGeometry()
        val profile = AdaptiveTouchProfile()
        val taps = "да".map { tapFor(geometry, it, dxRatio = 0.4f).copy(synthetic = true) }
        profile.learnFromCommittedWord("ru", "да", taps, geometry)
        val tap = taps.first()
        assertEquals(tap.x to tap.y, profile.adjustTouch("ru", tap.x, tap.y, geometry, 'д'))
        profile.learnFromCommittedWord("ru", "да", taps.map { it.copy(synthetic = false) }, geometry)
        val before = profile.exportJson()
        profile.learnFromCommittedWord("ru", "да", "да".map { tapFor(geometry, it).copy(synthetic = true) }, geometry)
        assertEquals(before, profile.exportJson())
    }

    @Test
    fun incompleteProfileCannotClearCurrentAdaptation() {
        val geometry = ruGeometry()
        val profile = AdaptiveTouchProfile()
        profile.learnFromCommittedWord("ru", "да", "да".map { tapFor(geometry, it, dxRatio = 0.3f) }, geometry)
        val before = profile.exportJson()
        for (bad in listOf(
            """{"schemaVersion":1}""",
            """{"schemaVersion":1,"locales":{"ru":{"keys":{"а":{}}}}}""",
            """{"schemaVersion":1,"locales":{"ru":{"keys":{},"global":{"n":1,"dx":0,"dy":1}}}}""",
        )) {
            assertTrue(runCatching { profile.importJson(bad) }.isFailure)
            assertEquals(before, profile.exportJson())
        }
    }
}
