package controllima.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ToolVersionsTest {
    private val range = TestedRange("Tool", ToolVersion(1, 9, 2), 2, 10)

    @Test
    fun readsReleasesAndBuildsMadeFromThem() {
        assertEquals(ToolVersion(2, 2, 0), ToolVersion.parse("2.2.0"))
        assertEquals(ToolVersion(2, 2, 0), ToolVersion.parse(" v2.2.0\n"))
        assertEquals(ToolVersion(2, 2, 0), ToolVersion.parse("2.2"))
        assertEquals(ToolVersion(2, 2, 1), ToolVersion.parse("2.2.1-12-g1a2b3c4.m"))
        assertEquals(ToolVersion(3, 0, 0), ToolVersion.parse("3.0.0-rc.1"))
        listOf("", "HEAD-1a2b3c4", "development", "1a2b3c4", "2", "2.x", "2.2.0.1", "99999999999.0.0").forEach { assertNull(ToolVersion.parse(it), it) }
    }

    @Test
    fun acceptsTheWholeRangeWithNumericOrder() {
        listOf("1.9.2", "1.9.10", "1.10.0", "2.0.0", "2.9.9", "2.10.0", "2.10.57", "v2.10.1-dirty").forEach { assertNull(range.warning(it), it) }
    }

    @Test
    fun saysOnWhichSideAVersionIsOutside() {
        assertEquals("1.9.2 to 2.10.x", range.toString())
        listOf("1.9.1", "1.8.30", "0.99.0").forEach { assertTrue("Tool $it is older than" in assertNotNull(range.warning(it), it), it) }
        listOf("2.11.0", "3.0.0", "2.11.0-rc.1").forEach { assertTrue("Tool $it is newer than" in assertNotNull(range.warning(it), it), it) }
        val unknown = assertNotNull(range.warning("HEAD-1a2b3c4"))
        assertTrue("Tool HEAD-1a2b3c4 is not a release" in unknown && "1.9.2 to 2.10.x" in unknown, unknown)
    }
}
