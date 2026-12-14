package kumahub.torrent

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class TorrSrvTest {
    private val hash = "0123456789abcdef0123456789abcdef01234567"

    @Test fun magnetGivesHashAndTrackers() {
        Magnet.parse("magnet:?xt=urn:btih:${hash.uppercase()}&dn=x&tr=udp%3A%2F%2Fa%3A1&tr=http%3A%2F%2Fb%2Fannounce") shouldBe
            Magnet(hash, listOf("udp://a:1", "http://b/announce"))
    }

    @Test fun magnetRoundTrip() {
        val m = Magnet(hash, listOf("udp://a:1", "http://b/announce"))
        Magnet.parse(m.uri()) shouldBe m
        Magnet(hash, emptyList()).uri() shouldBe "magnet:?xt=urn:btih:$hash"
    }

    @Test fun statusWaitsForInfoThenListsTheFiles() {
        TorrentStatus.parse("""{"peers":0,"seeds":0,"rate":0,"hasInfo":false,"cacheSize":0}""").ready shouldBe false
        val s = TorrentStatus.parse("""{"peers":4,"hasInfo":true,"files":[{"idx":0,"name":"a/Vol 01.cbz","size":10},{"idx":1,"name":"b.rar","size":20}]}""")
        s.ready shouldBe true
        s.peers shouldBe 4
        s.files.map { it.idx to it.name } shouldBe listOf(0 to "a/Vol 01.cbz", 1 to "b.rar")
        s.files[1].size shouldBe 20
    }

    @Test fun badMagnetsAreRefused() {
        Magnet.parse("magnet:?xt=urn:btih:abc") shouldBe null
        Magnet.parse("https://nyaa.si/x") shouldBe null
        Magnet.parse("magnet:?dn=x") shouldBe null
    }

    @Test fun portLine() {
        TorrSrv.port("PORT 51234\n") shouldBe 51234
        TorrSrv.port("error") shouldBe null
    }
}
