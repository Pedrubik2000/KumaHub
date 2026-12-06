package kumahub.chardict

import java.io.File
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.Executors

class BuildResult(
    val media: List<MediaRef>,
    val failed: Map<MediaRef, String>,
    val unresolved: List<String>,
    val characters: Int,
    val skippedNoJapanese: Map<String, Int>,
    val resolved: List<String> = emptyList(),
    val notFound: List<String> = emptyList(),
    val error: String? = null,
)

class CharacterDictionaryBuilder(
    private val images: (String) -> ByteArray?,
    private val resizer: ImageResizer,
    private val anilist: AniListCharacters = AniListCharacters(),
    private val settings: DictSettings = DictSettings(),
    private val title: String = YomitanCharacterZip.DEFAULT_TITLE,
    private val imageThreads: Int = 6,
    private val mediaPauseMs: Long = 700,
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
    private val onProgress: (String) -> Unit = {},
) {
    fun buildForTitles(works: List<String>, out: File, followFranchise: Boolean = true): BuildResult {
        val appTitles = LinkedHashMap<MediaRef, MutableList<String>>()
        val unresolved = ArrayList<String>()
        val resolved = ArrayList<String>()
        val notFound = ArrayList<String>()
        for ((n, work) in works.withIndex()) {
            if (n > 0) sleep(mediaPauseMs)
            onProgress("Looking up $work")
            var refs = try { anilist.resolve(work, exact = true) } catch (e: IOException) { unresolved.add("$work: ${e.message}"); continue }
            if (refs.isEmpty()) { unresolved.add(work); notFound.add(work); continue }
            if (followFranchise) refs = anilist.franchise(refs, prequelsOnly = true)
            resolved.add(work)
            for (r in refs) appTitles.getOrPut(r) { ArrayList() }.add(work)
        }
        if (appTitles.isEmpty()) return BuildResult(emptyList(), emptyMap(), unresolved, 0, emptyMap(), emptyList(), notFound)
        val r = try {
            build(appTitles.keys.toList(), out, appTitles)
        } catch (e: AniListException) {
            val why = e.message ?: e.toString()
            return BuildResult(emptyList(), appTitles.keys.associateWith { why }, unresolved, 0, emptyMap(), emptyList(), notFound, why)
        }
        val failedWorks = r.failed.keys.flatMap { appTitles[it].orEmpty() }.toSet()
        return BuildResult(r.media, r.failed, unresolved, r.characters, r.skippedNoJapanese, resolved.filter { it !in failedWorks }, notFound)
    }

    fun buildForWork(anilistId: Int, type: String, dictTitle: String = title): Pair<ByteArray, BuildResult> {
        val media = anilist.franchise(listOf(MediaRef(anilistId, type.uppercase())), prequelsOnly = true)
        val tmp = File.createTempFile("kumahub-characters", ".zip")
        try {
            val r = build(media, tmp, dictTitle = dictTitle)
            return tmp.readBytes() to r
        } finally {
            tmp.delete()
        }
    }

    fun build(
        media: List<MediaRef>, out: File, appTitles: Map<MediaRef, List<String>> = emptyMap(), dictTitle: String = title,
    ): BuildResult {
        val unique = media.distinct()
        require(unique.isNotEmpty()) { "no media" }
        val fetched = ArrayList<Triple<MediaRef, String, List<Character>>>()
        val failed = LinkedHashMap<MediaRef, String>()
        val portraits = HashMap<String, ResizedImage?>()
        val pool = Executors.newFixedThreadPool(imageThreads.coerceAtLeast(1))
        try {
            for ((n, ref) in unique.withIndex()) {
                if (n > 0) sleep(mediaPauseMs)
                onProgress("Characters of $ref (${n + 1}/${unique.size})")
                val (mediaTitle, characters) = try {
                    anilist.fetchCharacters(ref)
                } catch (e: IOException) {
                    failed[ref] = e.message ?: e.toString()
                    continue
                }
                fetched.add(Triple(ref, mediaTitle, withPortraits(characters, portraits, pool)))
            }
        } finally {
            pool.shutdownNow()
        }
        if (fetched.isEmpty()) throw AniListException("AniList refused every media: $failed")

        val aliasByTitle = HashMap<String, MutableList<String>>()
        for ((ref, mediaTitle, _) in fetched) {
            val apps = appTitles[ref].orEmpty().filter { it != mediaTitle }
            if (apps.isNotEmpty()) aliasByTitle.getOrPut(mediaTitle) { ArrayList() }.addAll(apps.filter { it !in aliasByTitle[mediaTitle].orEmpty() })
        }

        val zip = YomitanCharacterZip(settings, dictTitle, "Character names from " + fetched.joinToString(", ") { it.second })
        var count = 0
        for ((_, mediaTitle, characters) in fetched) {
            val shown = aliasByTitle[mediaTitle]?.let { "$mediaTitle (${it.joinToString(" / ")})" } ?: mediaTitle
            for (c in characters) { zip.addCharacter(c, shown); count++ }
        }
        out.parentFile?.mkdirs()
        zip.writeFile(out)
        return BuildResult(fetched.map { it.first }, failed, emptyList(), count, zip.skippedNoJapaneseSummary)
    }

    private fun withPortraits(
        characters: List<Character>, cache: MutableMap<String, ResizedImage?>, pool: java.util.concurrent.ExecutorService,
    ): List<Character> {
        val urls = LinkedHashSet<String>()
        for (c in characters) {
            if (settings.showImage) c.imageUrl?.let(urls::add)
            if (settings.showSeiyuu) c.seiyuuImageUrl?.let(urls::add)
        }
        urls.removeAll(cache.keys)
        val jobs = urls.map { url -> Callable { url to runCatching { images(url)?.let(resizer::resize) }.getOrNull() } }
        for (f in pool.invokeAll(jobs, 10, java.util.concurrent.TimeUnit.MINUTES)) {
            if (f.isCancelled) continue
            val (url, image) = runCatching { f.get() }.getOrNull() ?: continue
            cache[url] = image
        }
        return characters.map { c ->
            val img = if (settings.showImage) c.imageUrl?.let { cache[it] } else null
            val va = if (settings.showSeiyuu) c.seiyuuImageUrl?.let { cache[it] } else null
            c.copy(
                imageBytes = img?.bytes, imageExt = img?.ext,
                imageWidth = img?.width?.takeIf { it > 0 }, imageHeight = img?.height?.takeIf { it > 0 },
                seiyuuImageBytes = va?.bytes, seiyuuImageExt = va?.ext,
                seiyuuImageWidth = va?.width?.takeIf { it > 0 }, seiyuuImageHeight = va?.height?.takeIf { it > 0 },
            )
        }
    }
}
