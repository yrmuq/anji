package com.yrmuq.anji.core.plugin

import com.yrmuq.anji.core.errors.AnjiErrorCode
import com.yrmuq.anji.core.errors.AnjiException
import com.yrmuq.anji.core.gesture.BackspaceSwipeController
import com.yrmuq.anji.data.AnjiPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackspaceSwipeAndDeepSeekTest {

    @Test
    fun backspaceSwipeSelectsCharacterByCharacterAndDeletesOnRelease() {
        val swipe = BackspaceSwipeController(activationSlopPx = 20f, pixelsPerChar = 25f)
        swipe.onTouchDown(x = 500f, availableCharsBeforeCursor = 10)

        // Small jitter below slop does not activate swipe
        assertNull(swipe.onTouchMove(485f))
        assertFalse(swipe.isSwiping)

        // Drag left 25px past slop -> 2 chars selected
        assertEquals(2, swipe.onTouchMove(455f))
        assertTrue(swipe.isSwiping)

        // Drag further left -> grows linearly by characters
        assertEquals(5, swipe.onTouchMove(380f))

        // Slide back right -> shrinks cleanly
        assertEquals(3, swipe.onTouchMove(430f))

        // Clamp to available characters
        assertEquals(10, swipe.onTouchMove(0f))

        // Release returns exact char count and resets
        assertEquals(10, swipe.onTouchUp())
        assertFalse(swipe.isSwiping)
    }

    @Test
    fun deepSeekVisibilityTriggerAndPresetMenuLogic() {
        val preset1 = PromptPreset("1", "Translate EN", "Translate to English")
        val preset2 = PromptPreset("2", "Fix Grammar", "Fix grammar")

        var cfg = DeepSeekConfig(enabled = false)
        val plugin = DeepSeekPlugin(configProvider = { cfg })
        assertFalse(plugin.isVisible(isSensitiveField = false))

        // Enabled with 1 preset -> visible on normal field, hidden on password field, runs immediately
        cfg = DeepSeekConfig(
            enabled = true,
            serverUrl = "https://api.deepseek.com/chat/completions",
            apiKey = "test-key",
            model = "deepseek-flash",
            presets = listOf(preset1),
        )
        assertTrue(plugin.isVisible(isSensitiveField = false))
        assertFalse(plugin.isVisible(isSensitiveField = true))
        assertEquals(PluginTriggerAction.RunImmediately(preset1), plugin.resolveTrigger(isSensitiveField = false))
        assertEquals(PluginTriggerAction.Unavailable, plugin.resolveTrigger(isSensitiveField = true))

        // Multiple presets -> opens preset chooser menu
        cfg = cfg.copy(presets = listOf(preset1, preset2))
        assertEquals(
            PluginTriggerAction.ShowPresetMenu(listOf(preset1, preset2)),
            plugin.resolveTrigger(isSensitiveField = false),
        )
    }

    @Test
    fun deepSeekTargetSelectionAndSensitiveFieldGuard() {
        val preset = PromptPreset("1", "Translate", "Translate")
        val cfg = DeepSeekConfig(
            enabled = true,
            serverUrl = "https://api.deepseek.com/chat/completions",
            apiKey = "test-key",
            model = "deepseek-flash",
            presets = listOf(preset),
        )
        val plugin = DeepSeekPlugin(configProvider = { cfg })

        val selTarget = plugin.selectTextTarget(selectedText = "world", fullFieldText = "hello world")
        assertEquals("world", selTarget?.textToProcess)
        assertTrue(selTarget?.isSelectionOnly == true)

        val fullTarget = plugin.selectTextTarget(selectedText = "", fullFieldText = "hello world")
        assertEquals("hello world", fullTarget?.textToProcess)
        assertFalse(fullTarget?.isSelectionOnly == true)

        try {
            plugin.execute("secret", preset, isSensitiveField = true)
            throw AssertionError("Expected AnjiException")
        } catch (e: AnjiException) {
            assertEquals(AnjiErrorCode.DEEPSEEK_SENSITIVE_FIELD, e.errorCode)
        }

        assertEquals(
            "https://api.deepseek.com/v1/chat/completions",
            DeepSeekPlugin.normalizeChatCompletionsUrl("https://api.deepseek.com/v1/"),
        )
        assertEquals(
            "https://api.deepseek.com/chat/completions",
            DeepSeekPlugin.normalizeChatCompletionsUrl("https://api.deepseek.com/"),
        )
        assertEquals(
            "Hello!",
            DeepSeekPlugin.parseCompletionText("""{"choices":[{"message":{"content":"  Hello!  "}}]}"""),
        )
    }

    @Test
    fun deepSeekDefaultsAndLegacyMigration() {
        assertEquals("https://api.deepseek.com/chat/completions", DeepSeekConfig.DEFAULT_SERVER_URL)
        assertEquals("deepseek-flash", DeepSeekConfig.DEFAULT_MODEL)
        assertFalse(DeepSeekConfig().hasConnectionDetails)
        assertTrue(DeepSeekConfig(apiKey = "sk-123").hasConnectionDetails)

        // Official legacy defaults migrate automatically
        val (migratedUrl, migratedModel) = AnjiPreferences.migrateLegacyDeepSeekDefaults(
            serverUrl = "https://api.deepseek.com/v1/chat/completions",
            model = "deepseek-chat",
        )
        assertEquals("https://api.deepseek.com/chat/completions", migratedUrl)
        assertEquals("deepseek-flash", migratedModel)

        // Custom third-party server keeps user's URL and model intact
        val (customUrl, customModel) = AnjiPreferences.migrateLegacyDeepSeekDefaults(
            serverUrl = "https://my-proxy.example/v1/chat/completions",
            model = "deepseek-chat",
        )
        assertEquals("https://my-proxy.example/v1/chat/completions", customUrl)
        assertEquals("deepseek-chat", customModel)
    }

    @Test
    fun distinguishesInvalidResponses() {
        for ((body, code) in listOf(
            "invalid" to AnjiErrorCode.DEEPSEEK_RESPONSE,
            "{}" to AnjiErrorCode.DEEPSEEK_NO_CHOICES,
            """{"choices":[{}]}""" to AnjiErrorCode.DEEPSEEK_EMPTY,
        )) {
            val failure = runCatching { DeepSeekPlugin.parseCompletionText(body) }.exceptionOrNull()
            assertEquals(code, (failure as AnjiException).errorCode)
        }
    }
}
