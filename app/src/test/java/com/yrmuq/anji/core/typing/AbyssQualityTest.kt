package com.yrmuq.anji.core.typing

import com.yrmuq.anji.core.dict.AospBinaryDict
import com.yrmuq.anji.core.layout.EnglishLanguagePack
import com.yrmuq.anji.core.layout.LanguagePack
import com.yrmuq.anji.core.layout.LayoutBuilder
import com.yrmuq.anji.core.layout.RussianLanguagePack
import com.yrmuq.anji.core.personal.PersonalDictionary
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale

class AbyssQualityTest {
    private data class Result(val case: TypingCase, val actual: String, val nanos: Long) {
        val outcome = when (actual) {
            case.expected -> "ok"
            case.typed -> "missed"
            else -> "wrong"
        }
    }

    // Outward-rounded percentages from 1.5.5 and the five-letter omission fix. Never derive limits from the run under test.
    private data class Limits(val minCases: Int, val minCorrectPct: Double, val maxWrongPct: Double)

    @Test fun russian() = evaluate(RussianLanguagePack, mapOf(
        InputKind.CLEAN to Limits(1100, 100.0, 0.0),
        InputKind.NEIGHBOR to Limits(1100, 89.0, 10.9),
        InputKind.SWAP to Limits(6200, 99.9, 0.1),
        InputKind.OMIT to Limits(950, 70.1, 28.5),
        InputKind.REPEAT to Limits(1100, 96.0, 4.0),
        InputKind.MIXED to Limits(750, 45.0, 29.1),
        InputKind.MIXED_TWO to Limits(750, 40.9, 16.6),
    ))

    @Test fun english() = evaluate(EnglishLanguagePack, mapOf(
        InputKind.CLEAN to Limits(1100, 100.0, 0.0),
        InputKind.NEIGHBOR to Limits(1050, 76.1, 18.5),
        InputKind.SWAP to Limits(5300, 99.8, 0.2),
        InputKind.OMIT to Limits(850, 47.1, 30.1),
        InputKind.REPEAT to Limits(1100, 94.7, 2.5),
        InputKind.MIXED to Limits(550, 14.8, 24.7),
        InputKind.MIXED_TWO to Limits(550, 1.0, 15.0),
    ))

    private fun evaluate(pack: LanguagePack, limits: Map<InputKind, Limits>) {
        val lang = pack.code
        val geometry = LayoutBuilder.computeGeometry(pack.letterRows, 1080f, 1080f * LayoutBuilder.GRID_HEIGHT_RATIO)
        val corpus = AbyssCorpus(geometry, lang)
        val file = assetFile("main_$lang.dict")
        val cases = corpus.cases(AospBinaryDict.fromFile(file, lang))
        // Screening must not fill the decoder's bounded dictionary cache.
        val dictionary = AospBinaryDict.fromFile(file, lang)
        val profile = AdaptiveTouchProfile()
        val personal = PersonalDictionary()
        val decoder = SpatialBeamDecoder()
        fun run(case: TypingCase): Result {
            val taps = corpus.touches(case.typed)
            val start = System.nanoTime()
            val replacement = decoder.decode(taps, case.typed, lang, geometry, profile, dictionary,
                personal, previousWord = null, suggestions = false, trailingSeparator = " ").autocorrectWord
            return Result(case, replacement ?: case.typed, System.nanoTime() - start)
        }
        cases.take(300).forEach { run(it) }
        val results = cases.map(::run)
        writeReport(lang, results)
        val failures = mutableListOf<String>()
        fun checkGroup(kind: String, group: List<Result>, limit: Limits) {
            if (group.size < limit.minCases) {
                failures.add("$lang $kind: only ${group.size} cases, expected at least ${limit.minCases}")
                return
            }
            val times = group.map { it.nanos }.sorted()
            fun us(p: Int) = times[(times.size * p - 1) / 100] / 1000
            val hits = group.count { it.outcome == "ok" }
            val wrong = group.count { it.outcome == "wrong" }
            val missed = group.size - hits - wrong
            val accuracy = hits * 100.0 / group.size
            val wrongRate = wrong * 100.0 / group.size
            val summary = String.format(Locale.ROOT,
                "%s %s n=%d ok=%d (%.2f%%) wrong=%d (%.2f%%) missed=%d p50=%dus p95=%dus p99=%dus",
                lang, kind, group.size, hits, accuracy, wrong, wrongRate, missed, us(50), us(95), us(99))
            println(summary)
            if (accuracy < limit.minCorrectPct || wrongRate > limit.maxWrongPct) {
                val examples = group.filter { it.outcome != "ok" }.take(5).joinToString {
                    "${it.case.typed} -> ${it.actual} (expected ${it.case.expected})"
                }
                failures.add("$summary\n$limit\n$examples")
            }
            // Catch sustained stalls, not one GC pause on a shared runner.
            if (us(95) > 50_000) failures.add("$summary\n95th percentile exceeded 50 ms")
        }
        for (kind in InputKind.entries) {
            checkGroup(kind.name, results.filter { it.case.kind == kind }, limits.getValue(kind))
        }
        if (lang == "ru") {
            // Longer words can hide regressions in the most ambiguous five-letter inputs.
            checkGroup("MIXED_TWO_5", results.filter {
                it.case.kind == InputKind.MIXED_TWO && it.case.typed.length == 5
            }, Limits(200, 13.8, 21.6))
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    private fun writeReport(lang: String, results: List<Result>) {
        val dir = System.getProperty("anji.qualityDir")?.let(::File) ?: return
        dir.mkdirs()
        File(dir, "$lang.tsv").bufferedWriter().use { out ->
            out.appendLine("kind\ttyped\texpected\tactual\toutcome\tns")
            for (r in results) with(r.case) {
                out.appendLine("$kind\t$typed\t$expected\t${r.actual}\t${r.outcome}\t${r.nanos}")
            }
        }
    }
}
