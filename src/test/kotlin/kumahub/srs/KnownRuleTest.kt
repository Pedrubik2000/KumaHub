package kumahub.srs

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** The SQL form (isKnown / isKnownSpelling / knownKeys) and the set form (knownLayers) of [KnownRule] agree on one fixture over all six tables. */
class KnownRuleTest {
    @TempDir lateinit var dir: File
    private val open = mutableListOf<SqlDb>()
    @AfterEach fun closeAll() = open.forEach { it.close() }

    @Test fun formsAgree() {
        val s = Srs(JdbcSqlDb(File(dir, "k.db")).also { open += it }, "a")
        s.replaceKnown(setOf("犬", "猫\tねこ", "猫", "犬2"))      // known_words: kumapie's list
        s.replaceMarked(setOf("空", "犬2"))                         // marked_words
        s.replaceJiten(KnownImport(1, setOf("は", "犬")), 10000, emptyList()) // jiten_words
        s.replaceAnki(setOf("山", "空", "鳥"), 1)                  // anki_words
        s.takeShared(5, setOf("木"))                                // shared_words: not a layer
        s.mark("犬2", false)                                        // my_marks: unknown wins over the list and the marks
        s.mark("鳥", false)                                         // ... and over a lone layer
        val keys = s.knownKeys()
        assertEquals(setOf("犬", "猫\tねこ", "猫", "は", "空", "山"), keys)
        for (w in listOf("犬", "猫", "は", "空", "山", "犬2", "鳥", "木")) assertEquals(w in keys, s.isKnownSpelling(w), w)
        assertTrue(s.isKnown("猫", "ねこ")); assertFalse(s.isKnown("鳥", "とり"))
        // by bare spelling, each word once, first layer wins: kumapie 犬 猫 | Jiten は | marks 空 | kuma3 山
        assertEquals(KnownLayers(2, 1, 1, 5, 1), s.knownLayers())
    }
}
