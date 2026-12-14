package kumahub.srs

import io.kotest.matchers.shouldBe
import org.json.JSONObject
import org.junit.jupiter.api.Test

class LocalCardsTest {
    private fun over(fields: Map<String, String?>): JSONObject = JSONObject(JSONObject(fields.filterValues { it != null }).toString())

    @Test fun hubRoundTripsThroughJsonAndABundleLikeMap() {
        val h = LocalCards.Hub("http://192.168.0.65:8769", "kumapie", "Tab S7+")
        LocalCards.Hub.of(LocalCards.text(over(h.fields()))) shouldBe h
        LocalCards.Hub.of(h.fields()::get) shouldBe h
        LocalCards.Hub.of(LocalCards.text(JSONObject().put("hub", JSONObject.NULL))) shouldBe null
        LocalCards.Hub.of(LocalCards.text(over(LocalCards.Hub("h", null, null).fields()))) shouldBe LocalCards.Hub("h", null, null)
    }

    @Test fun siblingRoundTrips() {
        val s = LocalCards.Sibling("kumapie PC kumahon", "Tab S7+", "http://h", "kumapie")
        LocalCards.Sibling.of(LocalCards.text(over(s.fields()))) shouldBe s
        LocalCards.Sibling.of(mapOf("name" to "n")::get) shouldBe LocalCards.Sibling("n", null)
    }

    @Test fun contextRoundTripsWithNulls() {
        val c = LocalCards.Context(5, "花子くん", "1", null, "ようせいさん", null)
        LocalCards.Context.parse(JSONObject(c.json().toString())) shouldBe c
        val full = LocalCards.Context(6, "t", "2", 58, "s", "a.jpg")
        LocalCards.Context.parse(JSONObject(LocalCards.addContext("k", "w", full).toString()).getJSONObject("context")) shouldBe full
    }

    @Test fun requestsCarryTheirFields() {
        LocalCards.answer("k", "w", 3, 1_797_000_000_123_456).let {
            it.getString("key") shouldBe "k"
            it.getInt("rating") shouldBe 3
            it.getLong("timeMs") shouldBe 1_797_000_000_123
            it.getLong("id") shouldBe 1_797_000_000_123_456
        }
        LocalCards.colours(listOf("a", "b")).getString("text") shouldBe "a\nb"
        LocalCards.cards(JSONObject(LocalCards.queue(7).put("cards", listOf(JSONObject().put("key", "x"))).toString())).map { it.getString("key") } shouldBe listOf("x")
        LocalCards.cards(JSONObject()) shouldBe emptyList()
    }

    @Test fun colourRowsRoundTrip() {
        val rows = listOf(Triple(0, 2, "u"), Triple(3, 1, "k"))
        LocalCards.colourRows(JSONObject(LocalCards.colourRows(rows).toString())) shouldBe rows
    }

    @Test fun undoAndMediaRequests() {
        LocalCards.undo("kumapie PC kumahon").getString("device") shouldBe "kumapie PC kumahon"
        LocalCards.media("kumahon_5 a.jpg") shouldBe "/media?name=kumahon_5+a.jpg"
    }
}
