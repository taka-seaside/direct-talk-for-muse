// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.core.tts

import gg.neighbor.musedive.core.link.stripControls

/** Bounded scans; no nested wildcard regex over reply text. Order follows design §10 F4. */
object TtsText {
    fun format(raw: String): String {
        val controlled = stripControls(raw.replace("\r\n", "\n").replace('\r', '\n'))
        val fenced = StringBuilder()
        var fence: Char? = null
        var fenceLength = 0
        for (line in controlled.lineSequence()) {
            val t = line.trimStart()
            val marker = t.firstOrNull()
            val count = if (marker == '`' || marker == '~') t.takeWhile { it == marker }.length else 0
            if (fence != null) {
                if (marker == fence && count >= fenceLength && t.drop(count).isBlank()) {
                    fence = null
                    fenced.append('\n')
                }
            } else if (count >= 3 && (marker == '~' || '`' !in t.drop(count))) {
                fenced.append("\nコード省略\n"); fence = marker; fenceLength = count
            } else fenced.append(line).append('\n')
        }
        // Inline backticks are removed before interpreting image/link syntax.
        val inline = fenced.toString().replace("`", "")
        val images = links(inline, images = true)
        val linked = links(images, images = false)
        val urls = StringBuilder()
        var i = 0
        while (i < linked.length) {
            val prefix = linked.startsWith("https://", i, true) || linked.startsWith("http://", i, true) || linked.startsWith("www.", i, true)
            if (prefix) {
                urls.append(" リンク ")
                while (i < linked.length && !linked[i].isWhitespace() && linked[i] !in "<>。！？、）)]}」』") i++
            } else urls.append(linked[i++])
        }
        val lines = urls.toString().lineSequence().mapNotNull { line ->
            var t = line.trim()
            if (t.contains('|') && t.all { it in "|:- \t" }) return@mapNotNull null
            t = t.trim('|').replace('|', '、')
            t = t.replace(Regex("^(?:[#>]\\s*)+"), "")
            t = t.replace(Regex("^(?:[-+*]\\s+|[0-9]+[.)]\\s+)"), "")
            if (t.length >= 3 && t.all { it in "-*_ " }) return@mapNotNull null
            t
        }.joinToString("\n")
        // Paired emphasis only; keep identifiers (some_name) and arithmetic (2 * 3).
        var emphasis = lines
        for (mark in listOf("**", "__", "*", "_")) emphasis = emphasis(emphasis, mark)
        val clean = buildString {
            var offset = 0
            var previous = -1
            while (offset < emphasis.length) {
                val cp = emphasis.codePointAt(offset); offset += Character.charCount(cp)
                val emoji = cp in 0x1F000..0x1FAFF || cp in 0x2600..0x27BF || cp in 0x2300..0x23FF ||
                    cp in 0xFE00..0xFE0F || cp == 0x200D
                if (emoji) { append(' '); continue }
                // Repeated underscores can belong to identifiers such as __init__ or snake__case.
                if (cp == previous && cp != '_'.code && !Character.isLetterOrDigit(cp) && !Character.isWhitespace(cp)) continue
                appendCodePoint(cp); previous = cp
            }
        }
        val folded = clean.replace(Regex("(?:リンク\\s*){2,}"), "リンク ")
            .replace(Regex("(?:コード省略\\s*){2,}"), "コード省略 ")
            .replace(Regex("[\\t \\x0B\\f]+"), " ")
            .replace(Regex(" *\\n *"), "\n").replace(Regex("\\n{3,}"), "\n\n").trim()
        return if (folded.codePoints().noneMatch { Character.isLetterOrDigit(it) }) "" else folded
    }

    private fun emphasis(s: String, marker: String): String {
        val out = StringBuilder(); var i = 0
        while (i < s.length) {
            fun ascii(c: Char) = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_'
            val underscore = marker[0] == '_'
            if (s.startsWith(marker, i) && (!underscore || i == 0 || !ascii(s[i - 1])) &&
                i + marker.length < s.length && !s[i + marker.length].isWhitespace()) {
                val end = s.indexOf(marker, i + marker.length)
                if (end > i + marker.length && !s[end - 1].isWhitespace() &&
                    (!underscore || end + marker.length == s.length || !ascii(s[end + marker.length])) &&
                    !(marker == "__" && s.substring(i + marker.length, end).all(::ascii))) {
                    out.append(s, i + marker.length, end); i = end + marker.length; continue
                }
            }
            out.append(s[i++])
        }
        return out.toString()
    }

    /** Scan matching parentheses once; malformed markup is kept and never swallowed. */
    private fun links(s: String, images: Boolean): String {
        val out = StringBuilder(); var i = 0
        // Precompute matching brackets/parentheses so malformed 64KiB inputs remain linear.
        val matches = IntArray(s.length) { -1 }; val brackets = ArrayDeque<Int>(); val parens = ArrayDeque<Int>()
        for (p in s.indices) when (s[p]) {
            '\n' -> { brackets.clear(); parens.clear() }
            '[' -> brackets.addLast(p)
            ']' -> if (brackets.isNotEmpty()) matches[brackets.removeLast()] = p
            '(' -> parens.addLast(p)
            ')' -> if (parens.isNotEmpty()) matches[parens.removeLast()] = p
        }
        while (i < s.length) {
            val start = if (images && s[i] == '!' && i + 1 < s.length && s[i + 1] == '[') i + 1 else i
            val eligible = if (images) start != i else s[i] == '[' && (i == 0 || s[i - 1] != '!')
            val close = if (eligible && s[start] == '[') matches[start] else -1
            val end = if (close >= 0 && close + 1 < s.length && s[close + 1] == '(') matches[close + 1] else -1
            if (end >= 0) {
                if (!images) out.append(s, start + 1, close)
                i = end + 1
            } else out.append(s[i++])
        }
        return out.toString()
    }

    /** UTF-16 engine limit, preserving every non-whitespace code point in order. */
    fun split(text: String, limit: Int = 2000): List<String> {
        require(limit >= 2)
        val chunks = mutableListOf<String>()
        fun emit(from: Int, until: Int) {
            var start = from
            while (start < until) {
                while (start < until && text[start].isWhitespace()) start++
                if (start == until) break
                var end = minOf(start + limit, until)
                if (end < until && text[end - 1].isHighSurrogate() && text[end].isLowSurrogate()) end--
                if (end < until) {
                    var soft = end
                    while (soft > start && text[soft - 1] !in "、, \t\n") soft--
                    if (soft > start) end = soft
                }
                text.substring(start, end).trim().takeIf { it.isNotEmpty() }?.let(chunks::add)
                start = end
            }
        }
        var start = 0; var i = 0
        while (i < text.length) {
            val c = text[i]
            val boundary = c in "。！？!?\n" || (c == '.' && (i + 1 == text.length || text[i + 1].isWhitespace()))
            i++
            if (boundary) {
                while (i < text.length && text[i] in "。！？!?」』）)]}〉》】”’\"'") i++
                emit(start, i); start = i
            }
        }
        emit(start, text.length)
        return chunks
    }

    fun chunks(raw: String, partial: Boolean, limit: Int = 2000): List<String> {
        val main = split(format(raw), limit)
        return if (main.isNotEmpty() && partial) main + split("途中までです", limit) else main
    }
}
