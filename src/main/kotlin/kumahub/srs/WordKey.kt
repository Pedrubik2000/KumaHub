package kumahub.srs

object WordKey {
    private val MOVED = mapOf("私[わたくし]" to "私[わたし]")
    private val RUBY = Regex("""([^\s\[\]]+)\[([^\]]*)]""")

    fun japaneseKeys(wordField: String, reading: String? = null): List<String> {
        val field = moved(wordField) ?: wordField
        val s = plain(field).replace(Regex(""":[0-9A-Za-z\-]*"""), "").replace(Regex("""[/*\\-]"""), "")
        val spelling = s.replace(RUBY, "$1").replace(Regex("""\s"""), "")
        if (spelling.isEmpty()) return emptyList()
        val read = reading?.let(::plain)?.trim()?.takeIf { it.isNotEmpty() } ?: s.replace(RUBY, "$2").replace(Regex("""\s"""), "")
        return listOf(japaneseKey(spelling, read), spelling)
    }

    fun moved(word: String): String? = MOVED.entries.firstOrNull { word.startsWith(it.key) }?.let { it.value + word.substring(it.key.length) }

    fun japaneseKey(written: String, reading: String): String = written + "\t" + hiragana(cleanReading(reading).ifBlank { written })

    fun cardKey(wordField: String, reading: String?): String? = japaneseKeys(wordField, reading).firstOrNull()?.let { "ja|$it" }

    fun lookupKey(word: String, reading: String): String? = cardKey(furigana(word, reading), reading)

    fun hiragana(s: String): String = buildString { for (c in s) append(if (c in 'ァ'..'ヶ') c - 0x60 else c) }

    fun cleanReading(r: String): String =
        if (r.any { it in 'a'..'z' || it in 'A'..'Z' } && r.any { it in 'ぁ'..'ゖ' || it in 'ァ'..'ヶ' }) "" else r

    private fun plain(field: String): String = field.replace(Regex("<[^>]*>"), "")
        .replace(Regex("&#(\\d+);")) { it.groupValues[1].toInt().toChar().toString() }
        .replace("&nbsp;", " ").replace("&quot;", "\"").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")

    fun furigana(word: String, reading: String): String {
        if (reading.isEmpty() || word.none { it.isKanji() }) return word
        val w = hiragana(word)
        val r = hiragana(reading)
        var p = 0
        while (p < w.length && p < r.length && w[p] == r[p] && !word[p].isKanji()) p++
        var q = 0
        while (p + q < w.length && p + q < r.length && w[w.length - 1 - q] == r[r.length - 1 - q] && !word[word.length - 1 - q].isKanji()) q++
        val base = word.substring(p, word.length - q)
        val ruby = reading.substring(p, reading.length - q)
        if (base.isEmpty() || ruby.isEmpty()) return "$word[$reading]"
        return word.substring(0, p) + (if (p > 0) " " else "") + base + "[" + ruby + "]" + word.substring(word.length - q)
    }

    private fun Char.isKanji() = this in '一'..'鿿' || this in '㐀'..'䶿' || this == '々'
}
