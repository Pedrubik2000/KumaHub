package kumahub.glossary

import org.json.JSONArray
import org.json.JSONObject

/**
 * A dictionary entry's glossary (Yomitan structured content) as a tree each app draws with its own native views, no
 * HTML, no WebView, no dictionary CSS. Blocks stack; a [Para]'s inlines flow (one AnnotatedString each). Roles are the
 * dictionary's `data.content` (Jitendex: "sense-group", "example-sentence", "forms", "attribution", ...), so an app can
 * style or hide a part by role. Same size limits as [GlossaryNodes] (a huge entry ends in "…").
 */
object GlossaryTree {
    sealed interface Inline

    /** [reading]: furigana over [text] (ruby). [link]: a word to look up (form-of target, an `a` element's href). */
    data class Text(
        val text: String,
        val bold: Boolean = false,
        val italic: Boolean = false,
        val size: Float = 1f,
        val strike: Boolean = false,
        val underline: Boolean = false,
        val color: String? = null,
        val reading: String? = null,
        val link: String? = null,
    ) : Inline

    /** A pill: part of speech, field, usage note. [code] = the dictionary's short code (adj-no), [title] its long form. */
    data class Tag(val text: String, val title: String? = null, val code: String? = null) : Inline

    /** A picture from the dictionary's files ([path] inside its folder). [em]: sized in em (an EPWING letter drawn as an image). */
    data class Img(val path: String, val width: Double? = null, val height: Double? = null, val em: Boolean = false, val title: String? = null) : Inline

    data object Break : Inline

    sealed interface Block

    data class Para(val inlines: List<Inline>) : Block {
        val text: String get() = inlines.joinToString("") { when (it) { is Text -> it.text; is Tag -> it.text; Break -> "\n"; is Img -> "" } }
    }

    /** A part with a role; [summary] + [open] when it folds (details). */
    data class Box(val role: String?, val blocks: List<Block>, val summary: Para? = null, val open: Boolean = true) : Block

    /** [Item.marker]: the dictionary's own marker ("①"), else the app numbers (ordered) or bullets the items. */
    data class ListBlock(val ordered: Boolean, val items: List<Item>, val role: String? = null) : Block
    data class Item(val blocks: List<Block>, val marker: String? = null)

    data class Table(val rows: List<List<Cell>>, val role: String? = null) : Block
    data class Cell(val blocks: List<Block>, val header: Boolean = false, val colSpan: Int = 1, val rowSpan: Int = 1)

    /** One dictionary's glossary items (the raw JSON array hoshidicts returns); several items = an ordered list. */
    fun parse(raw: String, budget: GlossaryNodes.Budget = GlossaryNodes.Budget()): List<Block> {
        val b = Builder(budget)
        val a = runCatching { JSONArray(raw) }.getOrNull() ?: return b.blocks(raw, Style())
        val items = (0 until a.length()).map { b.blocks(a.get(it), Style(), item = true) }.filter { it.isNotEmpty() }
        val out = if (items.size == 1) items[0] else listOf(ListBlock(true, items.map { Item(it) }))
        return if (budget.cut) out + Para(listOf(Text("…"))) else out
    }

    /** "N senses" of a parsed glossary: Jitendex's sense groups, else the items of a several-item glossary, else 1. */
    fun senses(blocks: List<Block>): Int {
        val top = blocks.firstOrNull() as? ListBlock ?: return 1
        return when {
            top.role == "sense-groups" -> top.items.count { (it.blocks.singleOrNull() as? Box)?.role == "sense-group" }.coerceAtLeast(1)
            top.role == null && top.ordered && blocks.size <= 2 -> top.items.size // parse's list of items (+ a cut "…")
            else -> 1
        }
    }

    /** The first meaning line (a collapsed dictionary's header), "" when it has none. */
    fun firstMeaning(raw: String): String = GlossaryNodes.meaningLines(GlossaryNodes.build(raw)).firstOrNull().orEmpty()

    private val PILL = Regex("(?i)part-?of-?speech|^pos\$|tag")

    private data class Style(
        val bold: Boolean = false, val italic: Boolean = false, val size: Float = 1f, val strike: Boolean = false,
        val underline: Boolean = false, val color: String? = null, val link: String? = null,
    )

    private class Out {
        val blocks = ArrayList<Block>()
        var inl = ArrayList<Inline>()
        fun flush() {
            if (inl.any { it !is Break && (it !is Text || it.text.isNotBlank()) }) blocks += Para(inl)
            inl = ArrayList()
        }
        fun block(b: Block) { flush(); blocks += b }
    }

    private class Builder(val budget: GlossaryNodes.Budget) {
        fun blocks(node: Any?, st: Style, item: Boolean = false, depth: Int = 0): List<Block> {
            val out = Out()
            if (item && node is JSONArray && node.length() == 2 && node.opt(0) is String && node.opt(1) is JSONArray) {
                val rules = node.getJSONArray(1) // a form-of item: [dictionary form, [inflection rules]]
                text(out, (0 until rules.length()).joinToString(", ") { rules.optString(it) } + " of ", st)
                text(out, node.getString(0), st.copy(link = node.getString(0)))
            } else walk(node, st, out, depth)
            out.flush()
            return out.blocks
        }

        fun text(out: Out, s: String, st: Style, reading: String? = null) {
            if (s.isEmpty()) return
            if (budget.chars <= 0) { budget.cut = true; return }
            val t = if (s.length > budget.chars) { budget.cut = true; s.take(budget.chars) } else s
            budget.chars -= t.length
            val parts = t.split('\n')
            parts.forEachIndexed { i, p ->
                if (i > 0) out.inl += Break
                if (p.isNotEmpty()) out.inl += Text(p, st.bold, st.italic, st.size, st.strike, st.underline, st.color, reading, st.link)
            }
        }

        fun walk(node: Any?, st: Style, out: Out, depth: Int) {
            if (depth > GlossaryNodes.MAX_DEPTH || budget.chars <= 0) { if (budget.chars <= 0) budget.cut = true; return }
            when (node) {
                null, JSONObject.NULL -> {}
                is String -> text(out, node, st)
                is JSONArray -> for (i in 0 until node.length()) walk(node.get(i), st, out, depth + 1)
                is JSONObject -> when (node.optString("type")) {
                    "text" -> text(out, node.optString("text"), st)
                    "structured-content" -> walk(node.opt("content"), st, out, depth + 1)
                    "image" -> image(node, out)
                    else -> element(node, st, out, depth)
                }
                else -> text(out, node.toString(), st)
            }
        }

        private fun element(node: JSONObject, st0: Style, out: Out, depth: Int) {
            val tag = node.optString("tag")
            val css = node.optJSONObject("style")
            if (css?.optString("display") == "none") return
            val st = style(st0, css)
            val data = node.optJSONObject("data")
            val role = data?.optString("content")?.ifBlank { null }
            val child = node.opt("content")
            val d = depth + 1
            if (data != null && tag !in BLOCKS && data.keys().asSequence().any { k -> PILL.containsMatchIn(k) || PILL.containsMatchIn(data.optString(k)) }) {
                plain(child).trim().takeIf { it.isNotEmpty() }?.let {
                    out.inl += Tag(it, node.optString("title").ifBlank { null }, data.optString("code").ifBlank { null })
                }
                return
            }
            when (tag) {
                "br" -> out.inl += Break
                "rp", "rt" -> {}
                "img" -> image(node, out)
                "ruby" -> ruby(child, st, out)
                "a" -> walk(child, st.copy(link = node.optString("href").ifBlank { plain(child) }), out, d)
                "ul", "ol" -> out.block(ListBlock(tag == "ol", items(child, st, d), role))
                "table" -> out.block(Table(rows(child, st, d), role))
                "details" -> {
                    val kids = list(child)
                    val sum = kids.firstOrNull { it is JSONObject && it.optString("tag") == "summary" }
                    val summary = sum?.let { blocks((it as JSONObject).opt("content"), st.copy(bold = true), depth = d).filterIsInstance<Para>().firstOrNull() }
                    out.block(Box(role, kids.filter { it !== sum }.flatMap { blocks(it, st, depth = d) }, summary, summary == null || node.optBoolean("open", false))) // no title = nothing to open it by: open
                }
                in BLOCKS -> {
                    val inner = blocks(child, st.copy(bold = st.bold || tag == "th" || tag == "summary"), depth = d)
                    out.flush()
                    if (role != null) out.blocks += Box(role, inner) else out.blocks += inner
                }
                else -> walk(child, st, out, d) // span and unknown tags: inline, with their style
            }
        }

        private fun ruby(child: Any?, st: Style, out: Out) {
            val kids = list(child)
            val base = kids.filterNot { it is JSONObject && it.optString("tag") in setOf("rt", "rp") }.joinToString("") { plain(it) }
            val reading = kids.filter { it is JSONObject && it.optString("tag") == "rt" }.joinToString("") { plain((it as JSONObject).opt("content")) }
            text(out, base, st, reading.ifBlank { null })
        }

        private fun items(child: Any?, st: Style, depth: Int): List<Item> = list(child).mapNotNull { k ->
            val li = k is JSONObject && k.optString("tag") == "li"
            val bs = if (li) {
                val o = k as JSONObject
                if (o.optJSONObject("style")?.optString("display") == "none") return@mapNotNull null
                val inner = blocks(o.opt("content"), style(st, o.optJSONObject("style")), depth = depth)
                o.optJSONObject("data")?.optString("content")?.ifBlank { null }?.let { listOf(Box(it, inner)) } ?: inner
            } else blocks(k, st, depth = depth)
            val marker = (k as? JSONObject)?.optJSONObject("style")?.optString("listStyleType")?.trim()
                ?.takeIf { it.length >= 3 && it.startsWith("\"") && it.endsWith("\"") }?.trim('"')
            bs.takeIf { it.isNotEmpty() }?.let { Item(it, marker) }
        }

        /** Every tr under the table (thead / tbody / tfoot are only wrappers). */
        private fun rows(child: Any?, st: Style, depth: Int): List<List<Cell>> = list(child).flatMap { k ->
            val o = k as? JSONObject ?: return@flatMap emptyList()
            when (o.optString("tag")) {
                "tr" -> listOf(list(o.opt("content")).mapNotNull { c ->
                    val cell = c as? JSONObject ?: return@mapNotNull null
                    val th = cell.optString("tag") == "th"
                    Cell(blocks(cell.opt("content"), style(st, cell.optJSONObject("style")).let { if (th) it.copy(bold = true) else it }, depth = depth + 1),
                        th, cell.optInt("colSpan", 1).coerceAtLeast(1), cell.optInt("rowSpan", 1).coerceAtLeast(1))
                })
                "thead", "tbody", "tfoot" -> rows(o.opt("content"), st, depth + 1)
                else -> emptyList()
            }
        }

        private fun image(node: JSONObject, out: Out) {
            val path = node.optString("path").ifBlank { null } ?: return
            fun dim(k: String) = node.optDouble(k, Double.NaN).takeIf { it.isFinite() }
            out.inl += Img(path, dim("width"), dim("height"), node.optString("sizeUnits") == "em",
                node.optString("title").ifBlank { node.optString("alt") }.ifBlank { null })
        }

        private fun style(st: Style, css: JSONObject?): Style {
            if (css == null) return st
            var s = st
            val w = css.opt("fontWeight")?.toString().orEmpty()
            if (w == "bold" || (w.toIntOrNull() ?: 0) >= 600) s = s.copy(bold = true)
            if (css.optString("fontStyle") == "italic") s = s.copy(italic = true)
            size(css.opt("fontSize"))?.let { s = s.copy(size = (s.size * it).coerceIn(0.5f, 2f)) }
            val deco = css.opt("textDecorationLine")?.toString().orEmpty()
            if ("line-through" in deco) s = s.copy(strike = true)
            if ("underline" in deco) s = s.copy(underline = true)
            css.optString("color").ifBlank { null }?.let { s = s.copy(color = it) }
            return s
        }

        private fun size(v: Any?): Float? = when (v) {
            is Number -> v.toFloat()
            is String -> when {
                v.endsWith("em") -> v.removeSuffix("em").toFloatOrNull()
                v.endsWith("%") -> v.removeSuffix("%").toFloatOrNull()?.div(100)
                v == "small" || v == "smaller" -> 0.85f
                v == "large" || v == "larger" -> 1.2f
                else -> null
            }
            else -> null
        }?.takeIf { it.isFinite() }

        private fun list(n: Any?): List<Any?> = when (n) { is JSONArray -> (0 until n.length()).map { n.get(it) }; null, JSONObject.NULL -> emptyList(); else -> listOf(n) }

        private fun plain(n: Any?, d: Int = 0): String = if (d > GlossaryNodes.MAX_DEPTH) "" else when (n) {
            is String -> n
            is JSONArray -> (0 until n.length()).joinToString("") { plain(n.get(it), d + 1) }
            is JSONObject -> if (n.optString("type") == "text") n.optString("text") else if (n.optString("tag") in setOf("rt", "rp")) "" else plain(n.opt("content"), d + 1)
            else -> ""
        }
    }

    private val BLOCKS = setOf("div", "li", "summary", "details", "ul", "ol", "table", "thead", "tbody", "tfoot", "tr", "td", "th")
}
