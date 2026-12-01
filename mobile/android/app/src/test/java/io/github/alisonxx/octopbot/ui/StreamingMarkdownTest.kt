package io.github.alisonxx.octopbot.ui

import androidx.compose.ui.text.font.FontWeight
import io.github.alisonxx.octopbot.ui.chat.StreamingMarkdown
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamingMarkdownTest {
    @Test
    fun boldBulletsAndHeadingsLoseTheirMarks() {
        val out = StreamingMarkdown.render("## Plan\n- **Morning**: write\n  * nested `code`")
        assertEquals("Plan\n•  Morning: write\n  •  nested code", out.text)
        val bold = out.spanStyles.filter { it.item.fontWeight == FontWeight.SemiBold }.map { out.text.substring(it.start, it.end) }
        assertEquals(listOf("Plan", "Morning"), bold)
    }

    @Test
    fun unclosedMarksStayUntilTheirOtherHalfArrives() {
        assertEquals("a **bold", StreamingMarkdown.render("a **bold").text)
        assertTrue(StreamingMarkdown.render("a **bold").spanStyles.isEmpty())
    }

    @Test
    fun codeFencesDropTheirFenceLines() {
        assertEquals("\n- raw\n", StreamingMarkdown.render("```\n- raw\n```").text)
    }
}
