package io.github.alisonxx.octopbot.ui.chat

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight

/**
 * A reply still streaming, as one growing text: **bold** and `code` render, "- " items get bullets and "#" headings
 * lose their marks, without the full Markdown layout re-parsing on every token. Unclosed marks stay as typed until
 * their closing half arrives.
 */
object StreamingMarkdown {
    fun render(text: String): AnnotatedString = buildAnnotatedString {
        var inCode = false
        text.split('\n').forEachIndexed { index, raw ->
            if (index > 0) append('\n')
            val trimmed = raw.trimStart()
            when {
                trimmed.startsWith("```") -> inCode = !inCode
                inCode -> append(raw)
                trimmed.startsWith("- ") || trimmed.startsWith("* ") || trimmed.startsWith("+ ") -> {
                    append(raw.substring(0, raw.length - trimmed.length))
                    append("•  ")
                    inline(trimmed.substring(2))
                }
                trimmed.startsWith("#") -> {
                    val title = trimmed.trimStart('#').trim()
                    pushStyle(SpanStyle(fontWeight = FontWeight.SemiBold))
                    inline(title)
                    pop()
                }
                else -> inline(raw)
            }
        }
    }

    private fun AnnotatedString.Builder.inline(line: String) {
        var i = 0
        while (i < line.length) {
            val bold = line.startsWith("**", i)
            val code = !bold && line[i] == '`'
            val close = when {
                bold -> line.indexOf("**", i + 2)
                code -> line.indexOf('`', i + 1)
                else -> -1
            }
            if (close > 0) {
                val start = if (bold) i + 2 else i + 1
                pushStyle(
                    if (bold) SpanStyle(fontWeight = FontWeight.SemiBold) else SpanStyle(fontFamily = FontFamily.Monospace),
                )
                append(line.substring(start, close))
                pop()
                i = close + if (bold) 2 else 1
            } else {
                append(line[i])
                i++
            }
        }
    }
}
