package kumahub.glossary

object Reading {

    private const val SMALL = "ゃゅょぁぃぅぇぉゎャュョァィゥェォヮ"

    fun morae(reading: String): List<String> {
        val out = ArrayList<String>()
        for (c in reading) {
            if (c in SMALL && out.isNotEmpty()) out[out.size - 1] = out.last() + c else out += c.toString()
        }
        return out
    }

    data class Pitch(val morae: List<String>, val high: List<Boolean>, val downstep: Int, val name: String, val drop: Int)

    fun isHigh(i: Int, n: Int): Boolean = when {
        n == 0 -> i >= 1
        n == 1 -> i == 0
        else -> i in 1 until n
    }

    fun patternName(n: Int, moraCount: Int): String = when {
        n == 0 -> "heiban"
        n == 1 -> "atamadaka"
        n >= moraCount -> "odaka"
        else -> "nakadaka"
    }

    fun pitch(reading: String, n: Int): Pitch? {
        val m = morae(reading)
        if (m.isEmpty() || n < 0) return null
        return Pitch(m, m.indices.map { isHigh(it, n) }, n, patternName(n, m.size), if (n > 0) minOf(n, m.size) - 1 else -1)
    }

    fun positions(groups: List<List<Int>>): List<Int> = groups.flatten().distinct()


    private fun isKana(c: Char) = c in 'ぁ'..'ゖ' || c in 'ァ'..'ヺ'
    private fun hira(s: String) = s.map { if (it in 'ァ'..'ヺ') (it.code - 0x60).toChar() else it }.joinToString("")

    fun furigana(expression: String, reading: String): List<Pair<String, String>> {
        if (reading.isEmpty() || reading == expression) return listOf(expression to "")
        val groups = ArrayList<Pair<Boolean, String>>()
        for (c in expression) {
            val k = isKana(c)
            if (groups.isNotEmpty() && groups.last().first == k) groups[groups.size - 1] = k to (groups.last().second + c) else groups += k to c.toString()
        }
        if (groups.size == 1) return if (groups[0].first) listOf(expression to "") else listOf(expression to reading)
        val norm = hira(reading)
        fun match(g: Int, r: Int): List<Pair<String, String>>? {
            if (g >= groups.size) return if (r >= reading.length) emptyList() else null
            val (kana, text) = groups[g]
            if (kana) {
                if (!norm.startsWith(hira(text), r)) return null
                return match(g + 1, r + text.length)?.let { listOf(text to "") + it }
            }
            var found: List<Pair<String, String>>? = null
            for (i in reading.length downTo r + text.length) {
                val rest = match(g + 1, i) ?: continue
                if (found != null) return null
                found = listOf(text to reading.substring(r, i)) + rest
            }
            return found
        }
        match(0, 0)?.let { return it }
        var front = 0
        var rp = 0
        while (front < groups.size && groups[front].first && norm.startsWith(hira(groups[front].second), rp)) { rp += groups[front].second.length; front++ }
        var back = groups.size - 1
        var rb = reading.length
        while (back >= front && groups[back].first && rb - groups[back].second.length >= rp && norm.substring(rb - groups[back].second.length, rb) == hira(groups[back].second)) {
            rb -= groups[back].second.length; back--
        }
        if (front > back) return listOf(expression to reading)
        val out = ArrayList<Pair<String, String>>()
        for (i in 0 until front) out += groups[i].second to ""
        out += groups.subList(front, back + 1).joinToString("") { it.second } to reading.substring(rp, rb)
        for (i in back + 1 until groups.size) out += groups[i].second to ""
        return out
    }

}
