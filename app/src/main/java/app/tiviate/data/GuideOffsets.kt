package app.tiviate.data

/** Guide time per guide channel (hold OK on a channel → Guide time, an imd-tv idea, 0.7.4), as Settings keeps it. */
object GuideOffsets {
    private const val US = "\u001F"

    /** The steps offered, in minutes; Reddit (ex58): a few channels of a guide are only minutes off, so small steps too. */
    val STEPS = listOf(-180, -120, -90, -60, -45, -30, -15, -10, -5, 0, 5, 10, 15, 30, 45, 60, 90, 120, 180)

    fun decode(stored: Set<String>): Map<String, Int> =
        stored.mapNotNull { e -> e.split(US).takeIf { it.size == 2 }?.let { (ref, min) -> min.toIntOrNull()?.let { ref to it } } }.toMap()

    /** [ref] at [minutes]; 0 drops it. */
    fun with(stored: Set<String>, ref: String, minutes: Int): Set<String> =
        (decode(stored) - ref + (ref to minutes)).filterValues { it != 0 }.mapTo(LinkedHashSet()) { (r, m) -> "$r$US$m" }
}
