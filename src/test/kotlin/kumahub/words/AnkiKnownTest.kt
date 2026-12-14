package kumahub.words

import org.junit.Assert.assertEquals
import org.junit.Test

class AnkiKnownTest {
    @Test fun searchClauseTakesTheIntervalOrTheManualTag() {
        assertEquals("(prop:ivl>=21 or \"tag:_card-status::i+0-manually\")", AnkiKnown.clause(AnkiKnown.DEFAULT_DAYS))
        assertEquals("(prop:ivl>=1 or \"tag:_card-status::i+0-manually\")", AnkiKnown.clause(0))
    }
}
