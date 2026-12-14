package kumahub.anilist

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class AniListLoginTest {
    @Test fun urlUsesTheClient() {
        AniListLogin.url() shouldBe "https://anilist.co/api/v2/oauth/authorize?client_id=57597&response_type=token"
        AniListLogin.url(1) shouldBe "https://anilist.co/api/v2/oauth/authorize?client_id=1&response_type=token"
    }

    @Test fun tokenFromRedirect() {
        AniListLogin.token("  https://x/#access_token=aa.bb.cc&token_type=Bearer ") shouldBe "aa.bb.cc"
        AniListLogin.token("https://x/#token_type=Bearer") shouldBe null
    }

    @Test fun bareTokenMustLookLikeJwt() {
        AniListLogin.token(" aa.bb.cc\n") shouldBe "aa.bb.cc"
        AniListLogin.token("aa.bb") shouldBe null
        AniListLogin.token("aa..cc") shouldBe null
        AniListLogin.token("aa.b b.cc") shouldBe null
        AniListLogin.token("") shouldBe null
    }
}
