package kumahub.srs

import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue

class DeltaSyncTest {
    private val ver = mapOf("w:known" to 5L, "w:personal" to 6L, "w:streams" to 7L, "w:reviewed" to 8L, "p:a" to 3L, "p:b" to 9L, "c:a" to 4L)
    private val progress = JSONObject("""{"a":{"x":1},"b":{"x":2}}""")
    private val carded = JSONObject("""{"a":{"made":1}}""")

    private fun select(since: JSONObject?) = JSONObject().also {
        DeltaSync.select(it, since, "E1", ver, 3,
            part = { n -> if (n == "personal") JSONArray() else JSONObject().put("n", n) },
            keyed = { n -> if (n == "progress") progress else carded },
            events = { from -> JSONArray().apply { for (i in (from ?: 0) until 3) put(i) } })
    }

    private fun since(epoch: String, seq: Long, parts: JSONObject?) = JSONObject().put("epoch", epoch).put("seq", seq).apply { parts?.let { put("parts", it) } }

    @Test fun noSinceAnswersEverythingWhole() {
        val a = select(null)
        for (w in listOf("known", "personal", "streams")) assertTrue(a.has(w), w)
        assertEquals(setOf("a", "b"), a.getJSONObject("progress").keys().asSequence().toSet())
        assertFalse(a.has("parts_partial")); assertFalse(a.has("partial")); assertFalse(a.has("reviewed"))
        assertEquals(3, a.getJSONArray("events").length())
    }

    @Test fun currentVersionsLeaveOutWholeAndOldKeyed() {
        val have = JSONObject(ver as Map<*, *>).put("p:b", 2L) // the client's b is older
        val a = select(since("E1", 2, have))
        for (w in listOf("known", "personal", "streams", "reviewed")) assertFalse(a.has(w), w) // reviewed too: its version is current
        assertTrue(a.getBoolean("parts_partial"))
        assertEquals(listOf("b"), a.getJSONObject("progress").keys().asSequence().toList())
        assertEquals(0, a.getJSONObject("carded").length())
        assertTrue(a.getBoolean("partial")); assertEquals(1, a.getJSONArray("events").length())
    }

    @Test fun otherEpochAnswersInFull() {
        val a = select(since("E0", 2, JSONObject(ver as Map<*, *>)))
        assertTrue(a.has("known") && a.has("streams") && a.has("personal"))
        assertEquals(2, a.getJSONObject("progress").length())
        assertFalse(a.has("parts_partial")); assertFalse(a.has("partial")); assertEquals(3, a.getJSONArray("events").length())
    }

    @Test fun absorbRestoresLeftOutPartsFromCache() {
        val cache = JSONObject("""{"hub":"h","epoch":"E1","parts":{"w:known":5,"p:a":3,"p:b":2},"progress":{"a":{"x":1},"b":{"x":0}},"carded":{},"known":{"k":1}}""")
        val answer = JSONObject("""{"parts_partial":true,"partial":true,"progress":{"b":{"x":2}},"carded":{},"parts":{"w:known":5,"p:a":3,"p:b":9},"seq":{"epoch":"E1","top":3},"reviewed":["w"]}""")
        val kept = DeltaSync.absorb(answer, cache, "h")!!
        assertEquals(2, answer.getJSONObject("progress").length()) // a came from the cache
        assertEquals(2, answer.getJSONObject("progress").getJSONObject("b").getInt("x"))
        assertEquals(1, answer.getJSONObject("known").getInt("k"))
        assertEquals(9, kept.getJSONObject("parts").getInt("p:b")); assertTrue(kept.has("reviewed"))
    }

    @Test fun wholePartTheCacheLacksIsNotClaimed() {
        val cache = JSONObject("""{"epoch":"E1","parts":{"w:known":5,"w:reviewed":8,"p:a":3},"known":{}}""")
        val parts = DeltaSync.claim("E1", 4, cache).getJSONObject("parts")
        assertEquals(setOf("w:known", "p:a"), parts.keys().asSequence().toSet()) // reviewed is not cached: not claimed, so the hub sends it
        assertEquals(4L, DeltaSync.claim("E1", 4, cache).getLong("seq"))
    }

    @Test fun aSeqOutsideTheArrivalsAnswersEventsInFull() {
        for (seq in listOf(99L, -1L)) {
            val a = select(since("E1", seq, JSONObject(ver as Map<*, *>)))
            assertFalse(a.has("partial"), "seq $seq"); assertFalse(a.has("reviewed"), "seq $seq")
            assertEquals(3, a.getJSONArray("events").length(), "seq $seq")
        }
    }

    @Test fun absorbIsNullWithoutAnEpochOrWhenNothingIsNew() {
        assertNull(DeltaSync.absorb(JSONObject("""{"parts":{"w:known":5}}"""), null, "h")) // no seq / epoch
        val cache = JSONObject("""{"hub":"h","epoch":"E1","parts":{"w:known":5},"known":{}}""")
        assertNull(DeltaSync.absorb(JSONObject("""{"partial":true,"seq":{"epoch":"E1","top":3},"parts":{"w:known":5}}"""), cache, "h")) // same epoch + parts
        assertNotNull(DeltaSync.absorb(JSONObject("""{"seq":{"epoch":"E1","top":3},"parts":{"w:known":6}}"""), cache, "h")) // a version moved
    }

    @Test fun anAnswerWithoutPartialNeitherFillsNorKeepsReviewed() {
        val cache = JSONObject("""{"hub":"h","epoch":"E1","parts":{"w:reviewed":8,"p:a":3},"progress":{"a":{"x":1}},"carded":{},"reviewed":["old"]}""")
        val answer = JSONObject("""{"parts_partial":true,"progress":{},"seq":{"epoch":"E1","top":3},"parts":{"w:reviewed":9,"p:a":3}}""")
        val kept = DeltaSync.absorb(answer, cache, "h")!!
        assertFalse(answer.has("reviewed")) // not filled in from the cache
        assertFalse(kept.has("reviewed")) // not kept either
    }
}

