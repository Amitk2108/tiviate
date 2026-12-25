package app.tiviate.core.sports

import app.tiviate.core.match.SportsDetector

/**
 * The broadcasters ESPN's feeds list ("FDSNOH", "CBSSN", "TSN1") as playlists name their channels, and the country those
 * channels belong to. US networks are only looked for among channels tagged US (or not tagged at all): a Canadian
 * "USA Network" is another channel. Networks not listed here are looked for by their own name.
 */
object Networks {
    class Network(val names: List<String>, val country: String?)

    /** By the feed's name, folded (lower case, words apart). */
    private val TABLE = HashMap<String, Network>()

    private fun add(country: String?, feed: List<String>, vararg names: String) {
        val n = Network(names.toList(), country)
        feed.forEach { TABLE[key(it)] = n }
    }

    private fun us(feed: String, vararg names: String) = add("US", listOf(feed), *names)
    private fun ca(feed: String, vararg names: String) = add("CA", listOf(feed), *names)
    private fun gb(feed: String, vararg names: String) = add("GB", listOf(feed), *names)

    /** FanDuel Sports Network, called Bally Sports until 2024: the feed uses both short forms. */
    private fun fanDuel(region: String, vararg codes: String) = add(
        "US", codes.flatMap { listOf("FDSN$it", "BS$it") },
        "fanduel sports network $region", "fanduel sports $region", "bally sports $region", "fdsn $region",
    )

    private fun nbcSports(code: String, region: String) = add("US", listOf("NBCS$code", "NBC Sports $code", "NBC Sports $region"), "nbc sports $region", "nbcs $region")

    init {
        // National networks
        us("ESPN", "espn")
        us("ESPN2", "espn2", "espn 2")
        us("ESPNU", "espnu")
        us("ESPNEWS", "espnews")
        us("ESPN Deportes", "espn deportes")
        us("SEC Network", "sec network")
        us("SECN", "sec network")
        us("ACCN", "acc network")
        us("ACC Network", "acc network")
        us("BTN", "big ten network", "btn")
        us("Big Ten Network", "big ten network", "btn")
        us("FS1", "fox sports 1", "fs1")
        us("FS2", "fox sports 2", "fs2")
        us("FOX Deportes", "fox deportes")
        us("TNT", "tnt")
        us("TBS", "tbs")
        us("truTV", "trutv", "tru tv")
        us("NBA TV", "nba tv")
        us("NFL Net", "nfl network")
        us("NFL Network", "nfl network")
        us("NFL RedZone", "nfl redzone", "redzone")
        us("MLB Net", "mlb network")
        us("MLB Network", "mlb network")
        us("NHL Net", "nhl network")
        us("NHL Network", "nhl network")
        us("CBSSN", "cbs sports network")
        us("CBS Sports Network", "cbs sports network")
        us("USA Net", "usa network")
        us("USA Network", "usa network")
        us("Golf", "golf channel")
        us("GOLF Channel", "golf channel")
        us("Tennis Channel", "tennis channel")
        us("Tele", "telemundo")
        us("Telemundo", "telemundo")
        us("Universo", "universo")
        us("UNIVISION", "univision")
        us("UniMas", "unimas")
        us("TUDN", "tudn")
        us("beIN SPORTS", "bein sports")
        us("ION", "ion")
        // Regional sports networks
        us("MNMT", "monumental sports network", "monumental sports")
        us("MNMT2", "monumental sports network 2", "monumental sports 2")
        fanDuel("ohio", "OH")
        fanDuel("great lakes", "GL")
        fanDuel("detroit", "DET")
        fanDuel("florida", "FL")
        fanDuel("sun", "SUN")
        fanDuel("midwest", "MW")
        fanDuel("new orleans", "NO")
        fanDuel("oklahoma", "OK")
        fanDuel("south", "SO")
        fanDuel("southeast", "SE")
        fanDuel("southwest", "SW")
        fanDuel("wisconsin", "WI")
        fanDuel("indiana", "IN")
        fanDuel("north", "N")
        fanDuel("west", "W")
        fanDuel("socal", "SC")
        fanDuel("san diego", "SD")
        fanDuel("kansas city", "KC")
        fanDuel("arizona", "AZ")
        nbcSports("BA", "bay area")
        nbcSports("CA", "california")
        nbcSports("P", "philadelphia")
        nbcSports("PH", "philadelphia")
        nbcSports("B", "boston")
        nbcSports("BOS", "boston")
        us("CHSN", "chicago sports network", "chsn")
        us("SNLA", "spectrum sportsnet la", "spectrum sportsnet", "sportsnet la")
        us("Spectrum SportsNet", "spectrum sportsnet")
        us("SPECSN", "spectrum sportsnet")
        us("MSG", "msg")
        us("MSG2", "msg 2", "msg2", "msg sportsnet")
        us("MSGSN", "msg sportsnet", "msg 2", "msg2")
        us("MSG+", "msg plus", "msg sportsnet")
        us("MSGB", "msg buffalo", "msg western new york")
        us("YES", "yes network", "yes")
        us("NESN", "nesn")
        us("NESN+", "nesn plus")
        us("Marquee", "marquee sports network", "marquee")
        us("MARQ", "marquee sports network", "marquee")
        us("SNY", "sny", "sportsnet new york")
        us("MASN", "masn")
        us("MASN2", "masn2", "masn 2")
        // Sportsnet Pacific for the Canucks, SportsNet Pittsburgh for the Pirates and Penguins.
        add(null, listOf("SNP"), "sportsnet pacific", "sportsnet pittsburgh")
        us("SportsNet PIT", "sportsnet pittsburgh")
        us("ROOT SPORTS", "root sports")
        us("ROOT", "root sports")
        us("ALT", "altitude sports", "altitude")
        us("Altitude", "altitude sports", "altitude")
        us("SCHN", "space city home network")
        us("KJZZ", "kjzz")
        // Canada
        ca("TSN", "tsn")
        for (n in 1..5) ca("TSN$n", "tsn$n", "tsn $n")
        ca("SN", "sportsnet")
        ca("Sportsnet", "sportsnet")
        ca("SN1", "sportsnet one", "sportsnet 1", "sn1")
        ca("SNE", "sportsnet east")
        ca("SNO", "sportsnet ontario")
        ca("SNW", "sportsnet west")
        ca("SN360", "sportsnet 360")
        ca("RDS", "rds")
        ca("RDS2", "rds2", "rds 2")
        ca("TVA Sports", "tva sports")
        ca("TVAS", "tva sports")
        ca("TVAS2", "tva sports 2")
        ca("CBC", "cbc")
        ca("Citytv", "citytv", "city tv")
        ca("OneSoccer", "onesoccer")
        // Britain and Ireland
        gb("TNT Sports", "tnt sports")
        for (n in 1..4) gb("TNT Sports $n", "tnt sports $n")
        gb("Sky Sports", "sky sports")
        gb("Sky Sports Main Event", "sky sports main event")
        gb("Sky Sports Premier League", "sky sports premier league")
        gb("Sky Sports Football", "sky sports football")
        gb("Sky Sports F1", "sky sports f1")
        gb("Sky Sports Cricket", "sky sports cricket")
        gb("Sky Sports Golf", "sky sports golf")
        gb("Sky Sports Action", "sky sports action")
        gb("Sky Sports Arena", "sky sports arena")
        gb("Sky Sports Mix", "sky sports mix")
        gb("Premier Sports", "premier sports")
        gb("BBC One", "bbc one", "bbc 1")
        gb("BBC Two", "bbc two", "bbc 2")
        gb("ITV1", "itv1", "itv 1")
        gb("ITV4", "itv4", "itv 4")
        gb("Channel 4", "channel 4")
        // Elsewhere in Europe
        add("FR", listOf("Canal+ Sport"), "canal sport")
        add("ES", listOf("Movistar", "Movistar Plus"), "movistar")
        add("ES", listOf("Movistar LaLiga"), "movistar laliga", "m laliga")
        add("ES", listOf("Movistar Liga de Campeones"), "movistar liga de campeones", "m liga de campeones")
        add("NL", listOf("Ziggo Sport"), "ziggo sport")
        add(null, listOf("Eurosport", "Eurosport 1"), "eurosport 1", "eurosport")
        add(null, listOf("Eurosport 2"), "eurosport 2")
        add(null, listOf("Viaplay", "Viaplay Sports"), "viaplay sport")
    }

    /** What playlists call [feed]'s channels, or null when the table hasn't it. */
    fun of(feed: String): Network? = TABLE[key(feed)]

    /** "USA Network West", "TNT Pacific": a US network's other time zone, wanted only when nothing else is there. */
    fun westFeed(feed: String, channelName: String): Boolean {
        val n = of(feed) ?: return false
        if (n.country != "US" || n.names.any { WEST.containsMatchIn(it) }) return false
        return WEST.containsMatchIn(SportsDetector.fold(channelName))
    }

    private val WEST = Regex("""\b(west|pacific)\b""")

    private fun key(feed: String) = SportsDetector.fold(feed.replace("+", " plus ")).trim()
}
