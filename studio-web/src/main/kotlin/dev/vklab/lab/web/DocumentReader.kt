package dev.vklab.lab.web

import okhttp3.HttpUrl
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.parser.Parser
import org.jsoup.select.NodeFilter
import org.jsoup.select.NodeFilter.FilterResult.*
import org.jsoup.select.NodeTraversor
import java.nio.ByteBuffer

/** Passive text, never renderer input. The only URLs are data, never follow-up requests. */
internal object DocumentReader {
    private const val TEXT_LIMIT = 96_000
    private val challenge = Regex("""(?i)enable javascript|javascript (?:is )?required|please log in|sign in to continue|登录后|启用\s*javascript|checking your browser|just a moment|verify you are human""")
    private val controls = Regex("""[\p{Cf}\p{Cc}&&[^\r\n\t]]""")
    private val whitespace = Regex("""[\s\p{Z}]+""")
    private fun String.label(limit: Int) = replace(controls, "").replace(whitespace, " ").trim()
        .take(limit).trimEnd { it.isHighSurrogate() }

    fun parse(file: Download, original: String): Page {
        val (url, bytes, mime, charset, redirects) = file
        var title = url.host
        val outline = Outline(url)
        val content = if (mime == "text/html" || mime == "application/xhtml+xml") {
            val doc = Jsoup.parse(bytes.inputStream(), charset?.name(), url.toString(), Parser.htmlParser().setMaxDepth(128))
            title = doc.title().label(180).ifBlank { url.host }
            val login = doc.selectFirst("input[type=password]") != null
            val dynamic = doc.selectFirst("script, noscript") != null
            doc.select("script, style, noscript, template, nav, aside, footer, form, iframe, object, embed, svg, canvas, [hidden], [aria-hidden=true], .toc, .toolbar, .navbar, .copy-button, .anchor").remove()
            val primary = doc.selectFirst("article.doc") ?: doc.selectFirst("main, article, [role=main], #content")
            val target = url.fragment?.let { doc.getElementById(it) }
            val root = target?.closest("section, .sect1, .sect2, .sect3, .sect4") ?: primary ?: doc.body()
            NodeTraversor.filter(outline, root)
            var text = outline.text.toString().trim()
            val summary = doc.selectFirst("meta[name=description], meta[property=og:description]")
                ?.attr("content")?.label(800).orEmpty()
            if (login && (primary == null || text.length < 1200)) throw WebFailure("login_required", 200)
            if (text.length < 1200 && challenge.containsMatchIn("$title $text") || dynamic && text.length < 32)
                throw WebFailure("dynamic_or_restricted", 200)
            if (summary.isNotBlank() && !text.startsWith(summary)) text = "$summary\n\n$text"
            text
        } else {
            try {
                (charset ?: Charsets.UTF_8).newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
            } catch (_: java.nio.charset.CharacterCodingException) { throw WebFailure("invalid_text", 200) }
        }
        val text = content.replace(controls, "").replace("\r\n", "\n").replace('\r', '\n').trim('\n')
        if (text.isBlank()) throw WebFailure("empty", 200)
        val end = if (text.length <= TEXT_LIMIT) text.length
            else if (text[TEXT_LIMIT - 1].isHighSurrogate()) TEXT_LIMIT - 1 else TEXT_LIMIT
        return Page(title, url.toString(), 200, text.take(end), text.length > end || outline.cut, redirects,
            original, mime, outline.references)
    }

    /** One bounded jsoup traversal. Keep source whitespace in code, normalize layout elsewhere.
     * Cross-references have their own byte budget and are never inserted as executable markup. */
    private class Outline(private val url: HttpUrl) : NodeFilter {
        val text = StringBuilder()
        val references = mutableListOf<Reference>()
        var cut = false
        private var linkChars = 0
        private var visits = 0
        private val lists = ArrayDeque<Int>()
        private var cells = 0
        private var quoted = 0
        private var lineStart = true

        private fun newline() {
            if (cells > 0) {
                if (!lineStart && text.lastOrNull() != ' ') text.append(' ')
                return
            }
            if (text.lastOrNull() == ' ') text.setLength(text.length - 1)
            if (text.isNotEmpty() && text.last() != '\n') text.append('\n')
            lineStart = true
        }

        private fun emit(value: String) {
            if (value.isEmpty() || lineStart && value == " ") return
            if (lineStart && quoted > 0) text.append("> ".repeat(minOf(quoted, 4)))
            val trim = lineStart || text.lastOrNull() == ' '
            text.append(if (trim) value.trimStart(' ') else value)
            lineStart = false
        }

        private fun link(kind: String, address: String, label: String) {
            if (address.isBlank() || address.startsWith('#') || address.length > 2048 || '\\' in address ||
                '@' in address || address.any { it.isISOControl() } || linkChars > 4000 || references.size >= 20) return
            // Resolve against the accepted response only. Ignore untrusted <base> and tracking URLs.
            val resolved = url.resolve(address)?.toString()?.let(PublicAddress::normalize) ?: return
            val known = references.indexOfFirst { it.url == resolved && it.kind == kind }
            if (known < 0) {
                if (kind == "link" && references.count { it.kind == kind } >= 12) return
                val caption = label.label(120)
                if (linkChars + caption.length + resolved.length > 4600) return
                linkChars += caption.length + resolved.length
                references.add(Reference(kind, resolved, caption))
            }
            emit(" [${if (known < 0) references.size else known + 1}]")
        }

        override fun head(node: Node, depth: Int): NodeFilter.FilterResult {
            if (++visits % 256 == 0 && Thread.currentThread().isInterrupted) throw WebFailure("cancelled")
            if (text.length > TEXT_LIMIT || visits > 100_000) { cut = true; return STOP }
            if (node is TextNode) {
                val value = node.wholeText.replace(whitespace, " ")
                emit(if (cells > 0) value.replace("|", "\\|") else value)
            }
            if (node !is Element) return CONTINUE
            val tag = node.normalName()
            when (tag) {
                "pre" -> {
                    newline()
                    val code = node.wholeText()
                    val language = (node.selectFirst("code") ?: node).classNames()
                        .firstOrNull { it.startsWith("language-") }?.removePrefix("language-")
                        ?.takeIf { it.matches(Regex("""[\w+#.-]{1,24}""")) }.orEmpty()
                    val fence = if ("```" in code) "~~~" else "```"
                    emit(fence + language + "\n" + code + (if (code.endsWith('\n')) "" else "\n") + fence)
                    newline()
                    return SKIP_ENTIRELY
                }
                "code", "kbd", "samp" -> {
                    val value = node.wholeText().replace(whitespace, " ")
                    val tick = if ('`' in value) "``" else "`"
                    emit(tick + (if (cells > 0) value.replace("|", "\\|") else value) + tick)
                    return SKIP_ENTIRELY
                }
                "h1", "h2", "h3", "h4", "h5", "h6" -> { newline(); emit("#".repeat(tag[1].digitToInt()) + " ") }
                "ul", "ol" -> {
                    newline()
                    lists.addLast(if (tag == "ol") node.attr("start").toIntOrNull()?.coerceIn(1, 9999) ?: 1 else 0)
                }
                "li" -> {
                    newline()
                    val n = lists.lastOrNull() ?: 0
                    if (n > 0) lists[lists.lastIndex] = n + 1
                    text.append("  ".repeat((lists.size - 1).coerceIn(0, 5)))
                    emit(if (n > 0) "$n. " else "- ")
                }
                "blockquote" -> { newline(); quoted++ }
                "tr" -> { newline(); emit("| ") }
                "th", "td" -> cells++
                "br", "hr" -> newline()
                "img" -> {
                    val alt = node.attr("alt").label(180)
                    if (alt.isNotBlank()) emit(alt)
                    link("image", node.attr("src"), alt)
                }
                "video" -> {
                    link("poster", node.attr("poster"), node.attr("title"))
                    link("video", node.attr("src"), node.attr("title"))
                }
                "source" -> if (node.parent()?.normalName() == "video") link("video", node.attr("src"), node.attr("type"))
                "track" -> if (node.attr("kind") in listOf("subtitles", "captions"))
                    link("captions", node.attr("src"), node.attr("srclang") + " " + node.attr("label"))
                "p" -> if (node.parent()?.normalName() != "li" || node.elementSiblingIndex() != 0) newline()
                else -> if (node.isBlock) newline()
            }
            return CONTINUE
        }

        override fun tail(node: Node, depth: Int): NodeFilter.FilterResult {
            if (node !is Element) return CONTINUE
            when (node.normalName()) {
                "ul", "ol" -> { lists.removeLast(); newline() }
                "blockquote" -> { link("citation", node.attr("cite"), ""); quoted--; newline() }
                "a" -> link("link", node.attr("href"), node.text())
                "q" -> link("citation", node.attr("cite"), "")
                "td", "th" -> { emit(" | "); cells-- }
                "tr" -> {
                    newline()
                    if (node.elementSiblingIndex() == 0 && node.children().any { it.normalName() == "th" }) {
                        emit("|" + " --- |".repeat(node.childrenSize().coerceAtMost(128)))
                        newline()
                    }
                }
                else -> if (node.isBlock) newline()
            }
            return CONTINUE
        }
    }
}
