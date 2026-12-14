package kumahub.settings

object DictProfiles {
    const val MAIN = "main"

    fun newId(): String = java.util.UUID.randomUUID().toString().replace("-", "").take(12)
}
