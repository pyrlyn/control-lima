package controllima.shared

/** A `major.minor.patch` version. A leading `v` and anything after the numbers (`-rc.1`, `-12-gabc`, `+meta`) is ignored. */
data class ToolVersion(val major: Int, val minor: Int, val patch: Int) : Comparable<ToolVersion> {
    override fun compareTo(other: ToolVersion): Int = compareValuesBy(this, other, { it.major }, { it.minor }, { it.patch })

    override fun toString(): String = "$major.$minor.$patch"

    companion object {
        private val FORM = Regex("v?(\\d{1,6})\\.(\\d{1,6})(?:\\.(\\d{1,6}))?(?:[-+].*)?")

        /** Null when [text] does not start with a version number, as in `HEAD-1a2b3c4`. */
        fun parse(text: String): ToolVersion? {
            val (major, minor, patch) = FORM.matchEntire(text.trim())?.destructured ?: return null
            return ToolVersion(major.toInt(), minor.toInt(), patch.ifEmpty { "0" }.toInt())
        }
    }
}

/**
 * Versions of [tool] whose output ControlLima was checked against: from [oldest] up to every patch release
 * of the [newestMajor].[newestMinor] line.
 */
data class TestedRange(val tool: String, val oldest: ToolVersion, val newestMajor: Int, val newestMinor: Int) {
    override fun toString(): String = "$oldest to $newestMajor.$newestMinor.x"

    /** What to tell the user about an installed [version], or null when it is inside the range. */
    fun warning(version: String): String? {
        val installed = ToolVersion.parse(version)
        val problem = when {
            installed == null -> "is not a release that can be compared with"
            installed < oldest -> "is older than"
            installed.copy(patch = 0) > ToolVersion(newestMajor, newestMinor, 0) -> "is newer than"
            else -> return null
        }
        return "$tool $version $problem the versions ControlLima was checked against ($this); some data may be missing or wrong"
    }
}

/**
 * The one place that records the tested version range of each tool.
 *
 * The ranges rest on two things: the parser fixtures (Lima's were made with 2.2.0) and a comparison of the
 * JSON fields and commands ControlLima uses in the tools' source at the releases in the range. To add a
 * release, install it, run `./gradlew :server:integrationTest`, and widen the range when that passes.
 */
object ToolVersions {
    /** 2.0.0 is the first release with `limactl rename`; the JSON fields are the same up to 2.3.0. */
    val LIMA = TestedRange("Lima", ToolVersion(2, 0, 0), 2, 3)

    /** 0.8.1 is the first release with `colima status --json`; the fields that are read stay up to 0.10.2. */
    val COLIMA = TestedRange("Colima", ToolVersion(0, 8, 1), 0, 10)
}
