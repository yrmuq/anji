package com.yrmuq.anji.ime

import android.view.inputmethod.InputConnection
import com.yrmuq.anji.core.typing.EditorWindow
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Test

class WordEditTest {
    private val original = EditorWindow("go OMW", "", " ", 6)

    /** Simulate the subset of InputConnection used by a word edit, including deferred selection. */
    private class Editor {
        var text = "go OMW now"
        var start = 6
        var end = 6
        var current = true
        var composing = false
        var defer = false
        var rejectRestore = false
        var rejectCommit = false
        var relativeOnly = false
        var switchedOnBatchEnd = false
        var selections = 0
        var commits = 0
        private var pendingStart: Int? = null

        private val connection = Proxy.newProxyInstance(
            InputConnection::class.java.classLoader, arrayOf(InputConnection::class.java),
        ) { _, method, args ->
            when (method.name) {
                "beginBatchEdit" -> true
                "endBatchEdit" -> {
                    if (switchedOnBatchEnd) current = false
                    pendingStart?.let { start = it }
                    pendingStart = null
                    false
                }
                "setSelection" -> {
                    selections++
                    val from = args[0] as Int
                    val to = args[1] as Int
                    if (from == to && rejectRestore) false else {
                        if (defer && from != to) pendingStart = from else start = from
                        end = to
                        true
                    }
                }
                "getTextBeforeCursor" -> text.take(start).takeLast(args[0] as Int)
                "getTextAfterCursor" -> text.drop(end).take(args[0] as Int)
                "getSelectedText" -> text.substring(start, end)
                "commitText" -> {
                    commits++
                    if (rejectCommit) false else {
                        val value = args[0].toString()
                        val from = if (composing) 3 else start
                        text = text.replaceRange(from, end, value)
                        start = from + value.length
                        end = start
                        true
                    }
                }
                else -> error("Unexpected call: ${method.name}")
            }
        } as InputConnection

        fun write(window: EditorWindow, expected: String = "OMW", replacement: String = "On my way!") =
            connection.writeReplacement(window, expected, replacement, composing, { current }) { left ->
                if (relativeOnly) null else EditorWindow.read(text, 0, start, end, left, 1)
            }
    }

    @Test
    fun acknowledgedCompositionAvoidsSelectionAndAddsNoExtraSpace() {
        val editor = Editor().apply { composing = true }
        assertEquals(WordEdit.APPLIED, editor.write(original))
        assertEquals("go On my way! now", editor.text)
        assertEquals(0, editor.selections)
        assertEquals(1, editor.commits)
    }

    @Test
    fun selectionDeferredUntilBatchEndSupportsReplacementAndUndo() {
        val editor = Editor().apply { defer = true }
        assertEquals(WordEdit.APPLIED, editor.write(original))
        assertEquals("go On my way! now", editor.text)
        val replaced = requireNotNull(EditorWindow.read(editor.text, 0, editor.start, editor.end, 11, 1))
        assertEquals(WordEdit.APPLIED, editor.write(replaced, "On my way!", "OMW"))
        assertEquals("go OMW now", editor.text)
        assertEquals(2, editor.commits)
    }

    @Test
    fun relativeSelectionRequiresTheSameTextAndNeighbours() {
        val editor = Editor().apply { relativeOnly = true }
        assertEquals(WordEdit.APPLIED, editor.write(original))
        val changed = Editor().apply { relativeOnly = true; text = "no OMW now" }
        assertEquals(WordEdit.UNVERIFIED, changed.write(original))
        assertEquals(0, changed.commits)
    }

    @Test
    fun staleSessionOrUnconfirmedRestoreMustNotSendFallbackSpace() {
        val moved = Editor().apply { defer = true; switchedOnBatchEnd = true }
        assertEquals(WordEdit.UNVERIFIED, moved.write(original))
        assertEquals(0, moved.commits)
        val changed = Editor().apply { text = "go XYZ now"; rejectRestore = true }
        assertEquals(WordEdit.UNVERIFIED, changed.write(original))
        assertEquals(0, changed.commits)
        val rejected = Editor().apply { rejectCommit = true }
        assertEquals(WordEdit.UNCHANGED, rejected.write(original))
        assertEquals("go OMW now", rejected.text)
        assertEquals(6, rejected.start)
        assertEquals(rejected.start, rejected.end)
    }
}
