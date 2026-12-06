package kumahub.jiten

object JapaneseTextHelper {
    fun isKana(c: Char) = c in '぀'..'ゟ' || c in '゠'..'ヿ'
    fun isHiragana(c: Char) = c in '぀'..'ゟ'
    fun isKatakana(c: Char) = c in '゠'..'ヿ'

    fun isAllKana(s: CharSequence) = s.isNotEmpty() && s.all(::isKana)

    fun hiraganaToKatakana(s: String): String {
        if (s.none(::isHiragana)) return s
        val sb = StringBuilder(s.length)
        for (c in s) sb.append(if (isHiragana(c)) c + 0x60 else c)
        return sb.toString()
    }

    fun isAllHiragana(s: CharSequence) = s.isNotEmpty() && s.all(::isHiragana)
    fun isAllKatakana(s: CharSequence) = s.isNotEmpty() && s.all(::isKatakana)

    fun isKatakanaWordChar(c: Char) = c in 'ァ'..'ヺ' || c == 'ー'

    fun isLatinLetter(c: Char) = c in 'Ａ'..'Ｚ' || c in 'ａ'..'ｚ' || c in 'A'..'Z' || c in 'a'..'z'

    fun isAllLatin(s: CharSequence) = s.isNotEmpty() && s.all(::isLatinLetter)

    fun katakanaToHiragana(s: String): String {
        if (s.isEmpty() || s.none { it in 'ァ'..'ヶ' }) return s
        val sb = StringBuilder(s.length)
        for (c in s) sb.append(if (c in 'ァ'..'ヶ') c - 0x60 else c)
        return sb.toString()
    }

    fun toHiragana(text: String, convertLongVowelMark: Boolean = true): String {
        if (text.isEmpty()) return text
        val input = text.replace("ヶ", "ケ").replace("ヵ", "カ").replace("ゎ", "わ").replace("ヮ", "ワ")
        return try {
            WanaKana.toHiragana(input, convertLongVowelMark)
        } catch (e: WanaKana.NoVowelException) {
            WanaKana.toHiragana(input, false)
        }
    }

    fun isKanji(c: Char) = c in '一'..'鿿' || c in '㐀'..'䶿' || c in '豈'..'﫿'

    fun isKanji(codePoint: Int) = codePoint in 0x4E00..0x9FFF || codePoint in 0x3400..0x4DBF ||
        codePoint in 0x20000..0x2A6DF || codePoint in 0x2A700..0x2B73F || codePoint in 0x2B740..0x2B81F ||
        codePoint in 0x2B820..0x2CEAF || codePoint in 0xF900..0xFAFF || codePoint in 0x2F800..0x2FA1F

    fun isNumeralChar(c: Char) = c in '0'..'9' || c in '０'..'９' || c in "一二三四五六七八九十百千万億兆〇零"
}

internal fun String.isAsciiOrFullWidthLetter(): Boolean {
    val c = this[0]
    return c in 'a'..'z' || c in 'A'..'Z' || c in 'ａ'..'ｚ' || c in 'Ａ'..'Ｚ'
}
