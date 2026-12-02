package kumahub.srs

import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SyncProtocolTest {
    @Test fun stampsAreMs() {
        assertEquals(1_700_000_000_000L, SyncProtocol.toMs(1_700_000_000L)) // kumapie's epoch seconds
        assertEquals(1_700_000_000_123L, SyncProtocol.toMs(1_700_000_000_123L)) // already ms
        assertEquals(0L, SyncProtocol.toMs(0L))
        assertEquals(1_700_000_000_000L, SyncProtocol.readPlace(3.0, 12, 180, 1_700_000_000L).getLong("at"))
        assertFalse(SyncProtocol.bookPlace(5_000, null, 1L).has("len"))
    }

    @Test fun titlesAndItemKeys() {
        val n = SyncProtocol::normaliseTitle
        assertEquals("sousounofrieren", n("Sousou no Frieren, Vol. 3"))
        assertEquals(n("sousou no frieren"), n("Sousou no Frieren Chapter 12"))
        assertEquals("葬送のフリーレン", n("葬送のフリーレン 第3巻"))
        assertEquals("葬送のフリーレン", n("葬送のフリーレン（３）")) // full-width brackets and digit (NFKC)
        assertEquals("spyfamily", n("ＳＰＹ×ＦＡＭＩＬＹ 12巻"))
        assertEquals("rezerokarahajimeruisekaiseikatsu", n("Re:Zero kara Hajimeru Isekai Seikatsu (Light Novel) Vol. 5"))
        assertEquals("ひぐらしのなく頃に", n("ひぐらしのなく頃に 第1話"))
        assertEquals("86", n("86")) // a title that is only a number is kept
        assertEquals(false, n("JoJo Part 7") == n("JoJo Part 8")) // parts are different works
        assertEquals("al:154587", SyncProtocol.itemKey(154587, "whatever"))
        assertEquals("t:sousounofrieren", SyncProtocol.itemKey(null, "Sousou no Frieren Vol.1"))
        assertEquals("t:sousounofrieren", SyncProtocol.itemKey(0, "Sousou no Frieren"))
        assertEquals(null, SyncProtocol.itemKey(null, "!!!"))
    }

    @Test fun namesAndTheCardsRule() {
        assertEquals("kumahon Pixel 8a", SyncProtocol.deviceName(SyncProtocol.KUMAHON, "Pixel 8a"))
        assertEquals("hoshi SM-T970", SyncProtocol.deviceName(SyncProtocol.HOSHI, "SM-T970"))
        assertTrue(SyncProtocol.sendsCards("kumapie", "kumapie"))
        assertFalse(SyncProtocol.sendsCards("kumahon", "kumapie"))
        assertFalse(SyncProtocol.sendsCards(null, "kumapie")) // an old hub = another app
        assertFalse(SyncProtocol.sendsCards("", "kumapie"))
    }

    @Test fun theMergedViewTakesTheNewestAtPerItem() {
        val progress = JSONObject()
            .put("kumahon Tab", JSONObject()
                .put("read", JSONObject().put("al:1", SyncProtocol.readPlace(2.0, 30, null, 1_700_000_000_000L)).put("al:2", SyncProtocol.readPlace(1.0, 4, null, 1_700_000_000_000L)))
                .put("books", JSONObject().put("t:x", SyncProtocol.bookPlace(100, 9_000, 1_700_000_000_000L))))
            .put("Pixel-a1", JSONObject() // a seconds stamp, 100 s newer
                .put("read", JSONObject().put("al:1", JSONObject().put("vol", 3).put("page", 1).put("at", 1_700_000_100L))))
            .put("hoshi Tab", JSONObject().put("books", JSONObject().put("t:x", SyncProtocol.bookPlace(200, 9_500, 1_700_000_000_000L)))) // same at
            .put("old kumapie", JSONObject("""{"pos":{"e":[1,5]}}""")) // no read/books
        val m = SyncProtocol.merged(progress)
        assertEquals("Pixel-a1", m.read.getValue("al:1").device); assertEquals(3, m.read.getValue("al:1").place.getInt("vol"))
        assertEquals("kumahon Tab", m.read.getValue("al:2").device)
        assertEquals("hoshi Tab", m.books.getValue("t:x").device) // equal at: the smaller device name, on every device alike
        assertEquals(setOf("al:1", "al:2"), m.read.keys)
        assertFalse(progress.getJSONObject("kumahon Tab").getJSONObject("read").getJSONObject("al:1").getInt("vol") == 3) // never written back
    }
}
