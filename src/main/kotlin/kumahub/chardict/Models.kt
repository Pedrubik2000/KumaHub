package kumahub.chardict

data class CharacterTrait(val name: String, val spoiler: Int)

data class Character(
    val id: String,
    val name: String,
    val nameOriginal: String,
    val role: String,
    val source: String = "anilist",
    val sex: String? = null,
    val age: String? = null,
    val height: Int? = null,
    val weight: Int? = null,
    val bloodType: String? = null,
    val birthday: List<Int>? = null,
    val description: String? = null,
    val aliases: List<String> = emptyList(),
    val spoilerAliases: List<String> = emptyList(),
    val personality: List<CharacterTrait> = emptyList(),
    val roles: List<CharacterTrait> = emptyList(),
    val engagesIn: List<CharacterTrait> = emptyList(),
    val subjectOf: List<CharacterTrait> = emptyList(),
    val imageUrl: String? = null,
    val imageBytes: ByteArray? = null,
    val imageExt: String? = null,
    val imageWidth: Int? = null,
    val imageHeight: Int? = null,
    val firstNameHint: String? = null,
    val lastNameHint: String? = null,
    val seiyuu: String? = null,
    val seiyuuImageUrl: String? = null,
    val seiyuuImageBytes: ByteArray? = null,
    val seiyuuImageExt: String? = null,
    val seiyuuImageWidth: Int? = null,
    val seiyuuImageHeight: Int? = null,
)

data class DictSettings(
    val showImage: Boolean = true,
    val showTag: Boolean = true,
    val showDescription: Boolean = true,
    val showTraits: Boolean = true,
    val showSpoilers: Boolean = false,
    val honorifics: Boolean = true,
    val showSeiyuu: Boolean = true,
)

data class MediaRef(val id: Int, val type: String) {
    override fun toString() = "$type:$id"

    companion object {
        fun parse(s: String): MediaRef {
            val parts = s.split(':')
            return if (parts.size == 1) MediaRef(parts[0].trim().toInt(), "MANGA") else MediaRef(parts[1].trim().toInt(), parts[0].trim().uppercase())
        }
    }
}

data class MediaHit(val ref: MediaRef, val native: String?, val romaji: String?)
