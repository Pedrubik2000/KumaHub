package kumahub.chardict

object Kana {
    private fun isKanji(c: Int): Boolean =
        c in 0x4E00..0x9FFF || c in 0x3400..0x4DBF || c in 0x20000..0x2A6DF || c in 0x2A700..0x2B73F ||
            c in 0x2B740..0x2B81F || c in 0x2B820..0x2CEAF || c in 0x2CEB0..0x2EBEF || c in 0x30000..0x3134F ||
            c in 0x31350..0x323AF || c in 0xF900..0xFAFF || c in 0x2F800..0x2FA1F ||
            c == 0x3005

    private fun isHiragana(c: Int) = c in 0x3041..0x3096
    private fun isKatakana(c: Int) = c in 0x30A1..0x30F6 || c == 0x30FC

    fun containsKanji(text: String): Boolean = text.codePoints().anyMatch { isKanji(it) }

    fun containsJapanese(text: String): Boolean = text.codePoints().anyMatch { isKanji(it) || isHiragana(it) || isKatakana(it) }

    fun kataToHira(text: String): String = shift(text, 0x30A1..0x30F6, -0x60)

    fun hiraToKata(text: String): String = shift(text, 0x3041..0x3096, 0x60)

    private fun shift(text: String, range: IntRange, by: Int): String {
        val sb = StringBuilder(text.length)
        text.codePoints().forEach { sb.appendCodePoint(if (it in range) it + by else it) }
        return sb.toString()
    }

    private fun isSyllableBoundary(c: Char) = c == '\'' || c == '’' || c == '‘' || c == '-' || c == '.'

    private fun isConsonant(c: Char) = c in "bcdfghjklmnpqrstvwxyz"

    private fun isVowelOrY(c: Char) = c in "aiueoy"

    fun alphabetToKana(input: String): String {
        val chars = input.lowercase(java.util.Locale.ROOT).toCharArray()
        val result = StringBuilder()
        var i = 0
        while (i < chars.size) {
            val c = chars[i]
            if (isSyllableBoundary(c)) { i++; continue }
            val ascii = c in 'a'..'z' || c in 'A'..'Z'
            if (!ascii && c != ' ') { i++; continue }
            if (c == ' ') { result.append(' '); i++; continue }
            if (i + 1 < chars.size && chars[i] == chars[i + 1] && isConsonant(chars[i])) { result.append('っ'); i++; continue }
            if (i + 3 <= chars.size) {
                val k = ROMAJI[String(chars, i, 3)]
                if (k != null) { result.append(k); i += 3; continue }
            }
            if (i + 2 <= chars.size) {
                val k = ROMAJI[String(chars, i, 2)]
                if (k != null) { result.append(k); i += 2; continue }
            }
            if (chars[i] == 'n') {
                val next = chars.getOrNull(i + 1)
                if (next == null || !isVowelOrY(next)) { result.append('ん'); i++; continue }
            }
            result.append(ROMAJI[chars[i].toString()] ?: chars[i].toString())
            i++
        }
        return result.toString()
    }
}
