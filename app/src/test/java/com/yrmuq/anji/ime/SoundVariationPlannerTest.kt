package com.yrmuq.anji.ime

import com.yrmuq.anji.core.layout.KeyAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class SoundVariationPlannerTest {

    @Test
    fun previewWaitsForTheRequestedSampleAndPlaysAtMostOnceWhileOpen() {
        val preview = PendingSoundPreview()
        val first = SoundPlayParams(1, 0.1f, 0.1f, 1f)
        val latest = SoundPlayParams(2, 0.8f, 0.8f, 1f)
        preview.request(41, first)
        assertNull(preview.take(40))
        assertEquals(first, preview.take(41))
        assertNull(preview.take(41))
        preview.request(42, first)
        preview.request(43, latest)
        assertNull(preview.take(42))
        assertEquals(latest, preview.take(43))
        preview.request(44, latest)
        preview.cancel()
        assertNull(preview.take(44))
    }

    @Test
    fun avoidsBackToBackSampleRepeatsAndAppliesStereoPanAndCooldown() {
        val planner = SoundVariationPlanner(sampleCount = 10, random = Random(42))
        var prevIdx = -1
        var now = 1000L
        repeat(40) {
            val p = planner.plan(now, userVolumePercent = 80, action = KeyAction.CHARACTER, keyXRatio = 0.5f)
            assertNotNull(p)
            assertNotEquals("Must not repeat identical sample back-to-back", prevIdx, p!!.sampleIndex)
            prevIdx = p.sampleIndex
            now += 50L
        }

        // Cooldown (<8ms) suppresses duplicate trigger
        assertNull(planner.plan(now - 45L, userVolumePercent = 80, action = KeyAction.CHARACTER, keyXRatio = 0.5f))

        // Left side louder on left channel; right side louder on right channel
        val left = planner.plan(now + 100L, userVolumePercent = 80, action = KeyAction.CHARACTER, keyXRatio = 0.05f)!!
        val right = planner.plan(now + 200L, userVolumePercent = 80, action = KeyAction.CHARACTER, keyXRatio = 0.95f)!!
        assertTrue(left.leftVolume > left.rightVolume)
        assertTrue(right.rightVolume > right.leftVolume)
    }
}
