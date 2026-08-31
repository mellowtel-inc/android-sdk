package com.mellowtel.sdk.util

/**
 * HTML to Markdown conversion.
 *
 * Single pass, one character at a time, no regex.
 *
 * The first version ran ~25 whole-document regex passes and a quadratic list scan. On a 1.9 MB
 * Wikipedia article it never finished, and because `Matcher.find()` and tight CPU loops have no
 * suspension points, the surrounding `withTimeout` could not interrupt it: the job never completed,
 * never failed, and the node wedged permanently while still holding a live socket. A single linear
 * pass removes that whole class of failure rather than trying to bound it.
 *
 * The TypeScript SDKs use turndown; there is no comparable Kotlin port, so this covers the block
 * and inline elements that matter for scraped content.
 */
object HtmlToMarkdown {

    /** Documents past this size are truncated; nothing useful lies beyond it. */
    const val MAX_INPUT_CHARS = 4_000_000

    /** Content of these elements is dropped entirely. */
    private val SKIPPED = setOf("script", "style", "noscript", "svg", "template", "head")

    @JvmStatic
    fun convert(html: String): String {
        if (html.isBlank()) return ""
        val src = if (html.length > MAX_INPUT_CHARS) html.substring(0, MAX_INPUT_CHARS) else html

        val out = StringBuilder(src.length / 2)
        val listStack = ArrayDeque<Boolean>()      // true = ordered
        val orderCounters = ArrayDeque<Int>()
        val linkHrefs = ArrayDeque<String>()
        val quoteStarts = ArrayDeque<Int>()
        var skipUntil: String? = null
        var inPre = false
        var i = 0

        while (i < src.length) {
            val c = src[i]

            if (c != '<') {
                if (skipUntil == null) appendText(out, c, inPre)
                i++
                continue
            }

            val tagEnd = src.indexOf('>', i)
            if (tagEnd < 0) {                       // stray '<' at the very end
                if (skipUntil == null) appendText(out, c, inPre)
                i++
                continue
            }

            val closing = i + 1 < src.length && src[i + 1] == '/'
            val name = tagName(src, i, tagEnd, closing)

            // Inside a skipped element, look only for its closing tag.
            if (skipUntil != null) {
                if (closing && name == skipUntil) skipUntil = null
                i = tagEnd + 1
                continue
            }

            if (name.isEmpty() || name.startsWith("!")) {   // comments, doctype
                i = tagEnd + 1
                continue
            }

            if (!closing && name in SKIPPED) {
                // Void-style "<script/>" has nothing to skip.
                if (src[tagEnd - 1] != '/') skipUntil = name
                i = tagEnd + 1
                continue
            }

            when (name) {
                "h1", "h2", "h3", "h4", "h5", "h6" -> {
                    val level = name[1] - '0'
                    if (closing) newBlock(out) else {
                        newBlock(out); out.append("#".repeat(level)).append(' ')
                    }
                }
                "p", "div", "section", "article", "tr", "table", "ol_end" -> if (closing) newBlock(out)
                "br" -> out.append('\n')
                "hr" -> { newBlock(out); out.append("---"); newBlock(out) }
                "pre" -> {
                    inPre = !closing
                    newBlock(out)
                    out.append("```")
                    out.append('\n')
                }
                "code" -> if (!inPre) out.append('`')
                "strong", "b" -> out.append("**")
                "em", "i" -> out.append('*')
                "ul", "ol" -> {
                    if (closing) {
                        if (listStack.isNotEmpty()) { listStack.removeLast(); orderCounters.removeLast() }
                        if (listStack.isEmpty()) newBlock(out)
                    } else {
                        listStack.addLast(name == "ol")
                        orderCounters.addLast(0)
                        trimTrailingSpaces(out)
                    }
                }
                "li" -> if (!closing) {
                    trimTrailingSpaces(out)
                    if (out.isNotEmpty() && out.last() != '\n') out.append('\n')
                    val depth = maxOf(0, listStack.size - 1)
                    out.append("  ".repeat(depth))
                    if (listStack.lastOrNull() == true) {
                        val n = (orderCounters.removeLastOrNull() ?: 0) + 1
                        orderCounters.addLast(n)
                        out.append(n).append(". ")
                    } else {
                        out.append("* ")
                    }
                }
                "blockquote" -> {
                    if (closing) {
                        val start = quoteStarts.removeLastOrNull()
                        if (start != null && start <= out.length) {
                            val body = out.substring(start).trim()
                            out.setLength(start)
                            body.lineSequence().forEach { out.append("> ").append(it).append('\n') }
                        }
                        newBlock(out)
                    } else {
                        newBlock(out)
                        quoteStarts.addLast(out.length)
                    }
                }
                "a" -> {
                    if (closing) {
                        val href = linkHrefs.removeLastOrNull()
                        if (href != null) {
                            // Drop empty link text rather than emitting "[]()".
                            val open = out.lastIndexOf("[")
                            if (open >= 0 && out.substring(open + 1).isBlank()) out.setLength(open)
                            else out.append("](").append(href).append(')')
                        }
                    } else {
                        val href = attr(src, i, tagEnd, "href")
                        if (href != null) { linkHrefs.addLast(href); out.append('[') }
                    }
                }
                "img" -> {
                    val srcAttr = attr(src, i, tagEnd, "src")
                    if (srcAttr != null) {
                        out.append("![").append(attr(src, i, tagEnd, "alt") ?: "")
                            .append("](").append(srcAttr).append(')')
                    }
                }
            }
            i = tagEnd + 1
        }

        return tidy(out)
    }

    /** Appends one character of text content, collapsing whitespace outside <pre>. */
    private fun appendText(out: StringBuilder, c: Char, inPre: Boolean) {
        if (inPre) { out.append(c); return }
        if (c.isWhitespace()) {
            val last = out.lastOrNull()
            if (last != null && last != ' ' && last != '\n') out.append(' ')
        } else {
            out.append(c)
        }
    }

    private fun newBlock(out: StringBuilder) {
        trimTrailingSpaces(out)
        if (out.isEmpty()) return
        var newlines = 0
        var k = out.length - 1
        while (k >= 0 && out[k] == '\n') { newlines++; k-- }
        repeat(2 - minOf(newlines, 2)) { out.append('\n') }
    }

    private fun trimTrailingSpaces(out: StringBuilder) {
        while (out.isNotEmpty() && out.last() == ' ') out.setLength(out.length - 1)
    }

    /** Tag name, lowercased, without attributes or slashes. */
    private fun tagName(src: String, start: Int, tagEnd: Int, closing: Boolean): String {
        var j = start + 1
        if (closing) j++
        var k = j
        while (k < tagEnd && !src[k].isWhitespace() && src[k] != '/') k++
        return src.substring(j, k).lowercase()
    }

    /** Reads one attribute out of a tag without scanning the rest of the document. */
    private fun attr(src: String, start: Int, tagEnd: Int, name: String): String? {
        var j = start + 1
        while (j < tagEnd) {
            val idx = src.indexOf(name, j, ignoreCase = true)
            if (idx < 0 || idx >= tagEnd) return null
            val before = src[idx - 1]
            var k = idx + name.length
            while (k < tagEnd && src[k].isWhitespace()) k++
            if ((before.isWhitespace() || before == '<') && k < tagEnd && src[k] == '=') {
                k++
                while (k < tagEnd && src[k].isWhitespace()) k++
                if (k >= tagEnd) return null
                val quote = src[k]
                return if (quote == '"' || quote == '\'') {
                    val close = src.indexOf(quote, k + 1)
                    if (close < 0 || close > tagEnd) null else decode(src.substring(k + 1, close))
                } else {
                    var e = k
                    while (e < tagEnd && !src[e].isWhitespace()) e++
                    decode(src.substring(k, e))
                }
            }
            j = idx + name.length
        }
        return null
    }

    /** Final cleanup: decode entities, drop trailing spaces, collapse blank-line runs. */
    private fun tidy(sb: StringBuilder): String {
        val decoded = decode(sb.toString())
        val result = StringBuilder(decoded.length)
        var newlineRun = 0
        for (c in decoded) {
            if (c == '\n') {
                newlineRun++
                if (newlineRun <= 2) {
                    while (result.isNotEmpty() && result.last() == ' ') result.setLength(result.length - 1)
                    result.append('\n')
                }
            } else {
                // Leading spaces are kept on purpose: they carry list nesting depth.
                newlineRun = 0
                result.append(c)
            }
        }
        return result.toString().trim()
    }

    /** Entity decoding in a single pass. */
    private fun decode(s: String): String {
        if (s.indexOf('&') < 0) return s
        val out = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c != '&') { out.append(c); i++; continue }
            val semi = s.indexOf(';', i + 1)
            if (semi < 0 || semi - i > 12) { out.append(c); i++; continue }
            val entity = s.substring(i + 1, semi)
            val replacement = when {
                entity.startsWith("#x") || entity.startsWith("#X") ->
                    entity.drop(2).toIntOrNull(16)?.let { codePointOrNull(it) }
                entity.startsWith("#") ->
                    entity.drop(1).toIntOrNull()?.let { codePointOrNull(it) }
                else -> NAMED[entity]
            }
            if (replacement == null) { out.append(c); i++ } else { out.append(replacement); i = semi + 1 }
        }
        return out.toString()
    }

    private fun codePointOrNull(cp: Int): String? =
        if (cp in 1..0x10FFFF) String(Character.toChars(cp)) else null

    private val NAMED = mapOf(
        "nbsp" to " ", "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"",
        "apos" to "'", "mdash" to "—", "ndash" to "–", "hellip" to "…",
        "rsquo" to "'", "lsquo" to "'", "ldquo" to "“", "rdquo" to "”",
        "times" to "×", "middot" to "·", "bull" to "•", "copy" to "©", "reg" to "®"
    )
}
