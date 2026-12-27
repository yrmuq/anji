package com.yrmuq.anji.ime

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.SystemClock
import com.yrmuq.anji.core.layout.KeyAction
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

data class SoundPlayParams(
    val sampleIndex: Int,
    val leftVolume: Float,
    val rightVolume: Float,
    val playbackRate: Float,
)

/**
 * Anti-fatigue audio variation planner inspired by LeanType's CustomSoundManager:
 * - Picks randomly among multi-recorded switch samples without repeating the exact previous index
 * - Applies subtle random pitch jitter and slightly deeper tone for space/enter/backspace
 * - Modulates volume slightly during fast typing bursts (<140 ms between taps)
 * - Applies gentle spatial stereo panning matching key X position on the keyboard
 */
class SoundVariationPlanner(
    private val sampleCount: Int = 10,
    private val random: Random = Random.Default,
) {
    private var lastIndex: Int = -1
    private var lastPlayedMs: Long = 0L

    companion object {
        private const val PACK_MASTER_VOLUME = 0.85f
        private const val COOLDOWN_MS = 8L
        private const val BURST_WINDOW_MS = 140L
    }

    @Synchronized
    fun plan(
        nowMs: Long,
        userVolumePercent: Int,
        action: KeyAction,
        keyXRatio: Float,
    ): SoundPlayParams? {
        if (sampleCount <= 0 || userVolumePercent <= 0) return null
        val delta = nowMs - lastPlayedMs
        if (lastPlayedMs > 0L && delta in 0 until COOLDOWN_MS) return null
        lastPlayedMs = nowMs

        val idx = pickNonRepeatingIndex()
        val velocityFactor = if (delta in 1 until BURST_WINDOW_MS) {
            1.0f + ((BURST_WINDOW_MS - delta).toFloat() / BURST_WINDOW_MS) * 0.16f
        } else {
            1.0f
        }
        val keyVolMultiplier = when (action) {
            KeyAction.SPACE -> 0.92f
            KeyAction.BACKSPACE, KeyAction.ENTER -> 0.95f
            else -> 1.0f
        }

        val userVol = (userVolumePercent.coerceIn(0, 100) / 100f)
        val baseVol = (userVol * PACK_MASTER_VOLUME * keyVolMultiplier * velocityFactor).coerceIn(0.01f, 1.0f)

        val pan = ((keyXRatio.coerceIn(0f, 1f) - 0.5f) * 2f)
        val leftScale = (1.0f - pan.coerceAtLeast(0f) * 0.35f).coerceIn(0.15f, 1.0f)
        val rightScale = (1.0f + pan.coerceAtMost(0f) * 0.35f).coerceIn(0.15f, 1.0f)

        val basePitch = when (action) {
            KeyAction.SPACE -> 0.91f
            KeyAction.ENTER -> 0.94f
            KeyAction.BACKSPACE -> 0.95f
            else -> 1.00f
        }
        val jitter = (random.nextFloat() * 2f - 1f) * 0.045f
        val rate = (basePitch + jitter).coerceIn(0.75f, 1.25f)

        return SoundPlayParams(
            sampleIndex = idx,
            leftVolume = (baseVol * leftScale).coerceIn(0f, 1f),
            rightVolume = (baseVol * rightScale).coerceIn(0f, 1f),
            playbackRate = rate,
        )
    }

    private fun pickNonRepeatingIndex(): Int {
        if (sampleCount <= 1) {
            lastIndex = 0
            return 0
        }
        var picked = random.nextInt(sampleCount)
        if (picked == lastIndex) {
            picked = (picked + 1 + random.nextInt(sampleCount - 1)) % sampleCount
        }
        lastIndex = picked
        return picked
    }
}

/** Only the current volume preview may play when its sample finishes loading. */
internal class PendingSoundPreview {
    private var waiting: Pair<Int, SoundPlayParams>? = null

    fun request(sampleId: Int, params: SoundPlayParams) {
        waiting = sampleId to params
    }

    fun take(sampleId: Int): SoundPlayParams? {
        val (expected, params) = waiting ?: return null
        if (sampleId != expected) return null
        cancel()
        return params
    }

    fun cancel() {
        waiting = null
    }
}

class KeySoundEngine(context: Context) {
    private val appContext = context.applicationContext
    private val planner = SoundVariationPlanner(sampleCount = AKKO_SAMPLE_PATHS.size)
    private val readySamples = Collections.newSetFromMap(ConcurrentHashMap<Int, Boolean>())
    private var soundPool: SoundPool? = null
    private var sampleIds: IntArray = IntArray(0)
    private val pendingPreview = PendingSoundPreview()

    companion object {
        private val AKKO_SAMPLE_PATHS = (1..10).map { "sounds/akko_lavenders/keypress_default_$it.ogg" }
    }

    @Synchronized
    fun warmUp() {
        if (soundPool != null) return
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val pool = SoundPool.Builder()
            .setMaxStreams(6)
            .setAudioAttributes(attrs)
            .build()
        pool.setOnLoadCompleteListener { loadedPool, sampleId, status ->
            if (loadedPool !== soundPool) return@setOnLoadCompleteListener
            val preview = pendingPreview.take(sampleId)
            if (status != 0) return@setOnLoadCompleteListener
            readySamples.add(sampleId)
            if (preview != null) play(loadedPool, sampleId, preview)
        }
        soundPool = pool
        val loaded = IntArray(AKKO_SAMPLE_PATHS.size)
        AKKO_SAMPLE_PATHS.forEachIndexed { idx, assetPath ->
            loaded[idx] = runCatching {
                appContext.assets.openFd(assetPath).use { afd ->
                    pool.load(afd, 1)
                }
            }.getOrDefault(0)
        }
        sampleIds = loaded
    }

    fun playKeypress(
        volumePercent: Int,
        action: KeyAction,
        keyXRatio: Float,
        preview: Boolean = false,
    ) {
        if (preview) cancelPreview()
        if (volumePercent <= 0) return
        if (soundPool == null) warmUp()
        val pool = soundPool ?: return
        val params = planner.plan(
            nowMs = SystemClock.elapsedRealtime(),
            userVolumePercent = volumePercent,
            action = action,
            keyXRatio = keyXRatio,
        ) ?: return

        val sampleId = sampleIds.getOrNull(params.sampleIndex) ?: 0
        if (sampleId != 0 && sampleId in readySamples) {
            play(pool, sampleId, params)
        } else if (preview && sampleId != 0) {
            pendingPreview.request(sampleId, params)
        }
    }

    private fun play(pool: SoundPool, sampleId: Int, params: SoundPlayParams) {
        pool.play(sampleId, params.leftVolume, params.rightVolume, 1, 0, params.playbackRate)
    }

    fun cancelPreview() {
        pendingPreview.cancel()
    }

    @Synchronized
    fun release() {
        cancelPreview()
        soundPool?.release()
        soundPool = null
        sampleIds = IntArray(0)
        readySamples.clear()
    }
}
