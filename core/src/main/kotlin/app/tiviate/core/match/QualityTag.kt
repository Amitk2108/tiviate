package app.tiviate.core.match

import java.text.Normalizer

/** A channel's picture quality as its name tags it: 4 = 4K/UHD, 3 = FHD, 2 = HD, 1 = no tag, 0 = SD. */
object QualityTag {
    private val UHD = Regex("""\b(?:4K|8K|UHD|2160[PI])\b""")
    private val FHD = Regex("""\b(?:FHD|FULL ?HD|1080[PI])\b""")
    private val HD = Regex("""\b(?:HD|720[PI])\b""")
    private val SD = Regex("""\b(?:SD|LQ|576[PI]|480[PI])\b""")

    fun rank(name: String): Int {
        // NFKC turns styled letters ("ᴴᴰ") into plain ones.
        val n = Normalizer.normalize(name, Normalizer.Form.NFKC).uppercase()
        return when {
            UHD.containsMatchIn(n) -> 4
            FHD.containsMatchIn(n) -> 3
            HD.containsMatchIn(n) -> 2
            SD.containsMatchIn(n) -> 0
            else -> 1
        }
    }
}
