package kumahub.settings

import io.kotest.matchers.string.shouldMatch
import org.junit.jupiter.api.Test

class DictProfilesTest {
    @Test
    fun `an id is twelve hex`() {
        DictProfiles.newId() shouldMatch Regex("[0-9a-f]{12}")
    }
}
