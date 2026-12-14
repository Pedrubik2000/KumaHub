package kumahub.anilist

object AniListLogin {
    const val TV_CLIENT = 57597

    fun url(client: Int = TV_CLIENT) = "https://anilist.co/api/v2/oauth/authorize?client_id=$client&response_type=token"

    fun fromRedirect(redirect: String): String? = redirect.substringAfter('#', "").split('&')
        .firstOrNull { it.startsWith("access_token=") }?.substringAfter('=')?.takeIf { it.isNotBlank() }

    fun token(pasted: String): String? {
        val p = pasted.trim()
        return fromRedirect(p) ?: p.takeIf { it.split('.').size == 3 && it.split('.').none(String::isEmpty) && it.none(Char::isWhitespace) && '#' !in it }
    }
}
