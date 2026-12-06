package kumahub.srs

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class KnownRuleTest {
    @TempDir lateinit var dir: File
    private val open = mutableListOf<SqlDb>()
    @AfterEach fun closeAll() = open.forEach { it.close() }

    @Test fun formsAgree() {
        val s = Srs(JdbcSqlDb(File(dir, "k.db")).also { open += it }, "a")
        s.replaceKnown(setOf("犬", "猫\tねこ", "猫", "犬2"))
        s.replaceMarked(setOf("空", "犬2"))
        s.replaceJiten(KnownImport(1, setOf("は", "犬")), 10000, emptyList())
        s.replaceAnki(setOf("山", "空", "鳥"), 1)
        s.takeShared(5, setOf("木"))
        s.mark("犬2", false)
        s.mark("鳥", false)
        val keys = s.knownKeys()
        assertEquals(setOf("犬", "猫\tねこ", "猫", "は", "空", "山"), keys)
        for (w in listOf("犬", "猫", "は", "空", "山", "犬2", "鳥", "木")) assertEquals(w in keys, s.isKnownSpelling(w), w)
        assertTrue(s.isKnown("猫", "ねこ")); assertFalse(s.isKnown("鳥", "とり"))
        assertEquals(KnownLayers(2, 1, 1, 5, 1), s.knownLayers())
    }
}
