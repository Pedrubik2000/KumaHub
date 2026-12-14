package kumahub.setup

import kumahub.srs.PeerPrefs
import kumahub.srs.PeerSync
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SettingsPullTest {
    private val prefs = object : PeerPrefs {
        val m = HashMap<String, String>(mapOf(PeerSync.DEVICE_NAME to "Tab kumahon", PeerSync.SECRET to "s3cret"))
        override fun get(k: String) = m[k]
        override fun put(k: String, v: String?) { if (v == null) m.remove(k) else m[k] = v }
    }

    private val host = SiblingPull({ "kumapie tablet" })

    private fun ask(secrets: List<String>) = SettingsPull.pull(prefs) { device, body, sig ->
        host.answer(device, secrets, sig, body, mapOf("rd_token" to ("RD" to 5L), "empty" to ("" to 1L))) { k -> "shared.$k" }
    }

    @Test fun theHostAnswersOnceAndTheAnswerOpens() {
        val got = ask(listOf("s3cret"))
        assertTrue(got is SettingsPull.Result.Got)
        got as SettingsPull.Result.Got
        assertEquals(listOf("shared.rd_token"), got.names)
        assertEquals("RD", got.answer.getJSONObject("settings").getJSONObject("shared.rd_token").getString("v"))
        assertEquals(SettingsPull.Result.Already, ask(listOf("s3cret")))
    }

    @Test fun aWrongSecretFails() {
        assertEquals(SettingsPull.Result.Failed, ask(listOf("other")))
    }

    @Test fun notFollowingYetFails() {
        prefs.m.remove(PeerSync.SECRET)
        assertEquals(SettingsPull.Result.Failed, SettingsPull.pull(prefs) { _, _, _ -> error("not called") })
    }
}
