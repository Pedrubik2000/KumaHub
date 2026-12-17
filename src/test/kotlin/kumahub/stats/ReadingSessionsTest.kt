package kumahub.stats

import kumahub.srs.hub.HubStore
import kumahub.stats.ReadingSessions.Session
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class ReadingSessionsTest {
    @TempDir lateinit var dir: File

    private fun s(device: String, start: Long, end: Long = start + 60_000, chars: Int = 100) = Session(device, start, end, end - start, chars, 3, "T", "Vol. 1", 42)

    private fun body(device: String, vararg own: Session) = JSONObject().put("format", "kumapie-device-1").put("device", device).put("person", "me")
        .apply { put("progress", JSONObject().put(device, JSONObject("""{"pos":{"ep1":[1,2]}}"""))) }
        .also { ReadingSessions.addTo(it, device, own.toList()) }

    @Test fun roundTripKeepsEveryField() {
        val a = s("tab", 1_000)
        assertEquals(a, Session.of(a.json()))
        assertEquals("tab:1000", a.id)
        assertNull(Session.of(JSONObject().put("device", "x")))
        assertEquals(null, Session.of(JSONObject().put("device", "x").put("start", 5)).let { it!!.media })
    }

    @Test fun addToPutsOnlyTheDevicesOwnSessionsIntoItsProgressPart() {
        val b = JSONObject()
        ReadingSessions.addTo(b, "pc", listOf(s("pc", 1_000), s("tab", 2_000)))
        assertEquals(setOf("pc:1000"), b.getJSONObject("progress").getJSONObject("pc").getJSONObject("sessions").keySet())
        val empty = JSONObject()
        ReadingSessions.addTo(empty, "pc", emptyList())
        assertEquals(false, empty.has("progress"))
    }

    @Test fun hubKeepsAPartThatOnlyAddsSessionsAndEachDeviceGetsTheOthersOnce() {
        val hub = HubStore(File(dir, "hub.json"), "hub", person = "me")
        hub.merge(body("tab", s("tab", 1_000)))
        val again = hub.merge(body("tab", s("tab", 1_000), s("tab", 5_000)))
        assertEquals(listOf("tab:1000", "tab:5000"), ReadingSessions.others(again, "pc").map { it.id })
        val pc = hub.merge(body("pc", s("pc", 3_000)))
        assertEquals(listOf("tab:1000", "tab:5000"), ReadingSessions.others(pc, "pc").map { it.id })
        val tab = hub.merge(body("tab", s("tab", 1_000), s("tab", 5_000)))
        assertEquals(listOf("pc:3000"), ReadingSessions.others(tab, "tab").map { it.id })
        assertEquals(42L, ReadingSessions.others(tab, "tab").single().media)
    }

    @Test fun aLongerVersionOfTheSameSessionWins() {
        val answer = JSONObject().put("progress", JSONObject()
            .put("a", JSONObject().put("sessions", ReadingSessions.part(listOf(s("x", 1_000, 2_000)))))
            .put("b", JSONObject().put("sessions", ReadingSessions.part(listOf(s("x", 1_000, 9_000))))))
        assertEquals(listOf(9_000L), ReadingSessions.others(answer, "me").map { it.end })
    }
}
