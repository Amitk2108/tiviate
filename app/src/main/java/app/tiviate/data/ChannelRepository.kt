package app.tiviate.data

import kotlinx.coroutines.asCoroutineDispatcher
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.room.withTransaction
import app.tiviate.core.match.ChannelMatch
import app.tiviate.core.match.NameEditor
import app.tiviate.core.match.NameNormalizer
import app.tiviate.core.match.QualityFamily
import app.tiviate.data.db.CategoryRow
import app.tiviate.data.db.CustomGroupEntity
import app.tiviate.data.db.CustomGroupMemberEntity
import app.tiviate.data.db.EpgChannelEntity
import app.tiviate.data.db.GroupPrefEntity
import app.tiviate.data.db.GroupRow
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.db.ProgrammeEntity
import app.tiviate.data.db.TiviateDatabase
import app.tiviate.data.db.accountKey
import app.tiviate.data.db.chunkedIn
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * Whether [category] counts its channels from 1 instead of showing the playlist's numbers: "Number every group" (GitHub
 * discussion #56) or "Number favorites" for Favorites alone. All channels keeps the playlist's numbers.
 */
fun numbersFromOne(category: Category, eachGroup: Boolean, favorites: Boolean): Boolean =
    category != Category.All && (eachGroup || (favorites && category == Category.Favorites))

/** What the user is browsing/zapping through. Channels without a group appear only under [All]. */
sealed interface Category {
    data object All : Category
    data object Favorites : Category
    /** The favourites of every enabled playlist, playlist by playlist (Reddit: a Mi Box user's idea). */
    data object AllFavorites : Category
    /** Every channel of every enabled playlist, playlist by playlist (GitHub #139; off by default, it gets long). */
    data object AllChannels : Category
    /** What was watched last in every enabled playlist ("All playlists" in the groups, owner 11 Dec). */
    data object AllRecent : Category
    /** Every channel with an archive (an imd-tv idea, 0.7.4). */
    data object CatchUp : Category
    data object Recent : Category
    data class Group(val name: String) : Category
    /** A group the viewer made. */
    data class Custom(val id: Long, val name: String) : Category

    companion object {
        private const val TAG = "tiviate:"

        /** How the last opened category is saved (provider groups by name, as before). */
        fun remember(c: Category): String? = when (c) {
            All -> null
            Favorites -> "${TAG}favorites"
            AllFavorites -> "${TAG}allfavorites"
            AllChannels -> "${TAG}allchannels"
            AllRecent -> "${TAG}allrecent"
            CatchUp -> "${TAG}catchup"
            Recent -> "${TAG}recent"
            is Group -> c.name
            is Custom -> "${TAG}custom:${c.id}:${c.name}"
        }

        fun restore(saved: String?): Category = when {
            saved == null -> All
            saved == "${TAG}favorites" -> Favorites
            saved == "${TAG}allfavorites" -> AllFavorites
            saved == "${TAG}allchannels" -> AllChannels
            saved == "${TAG}allrecent" -> AllRecent
            saved == "${TAG}catchup" -> CatchUp
            saved == "${TAG}recent" -> Recent
            saved.startsWith("${TAG}custom:") -> saved.removePrefix("${TAG}custom:").let { rest ->
                rest.substringBefore(':').toLongOrNull()?.let { Custom(it, rest.substringAfter(':')) } ?: All
            }
            else -> Group(saved)
        }
    }
}

data class NowNext(val now: ProgrammeEntity?, val next: ProgrammeEntity?) {
    /** True once the programme on air has ended, or the next one has started. */
    fun isStaleAt(nowMs: Long): Boolean =
        (now != null && now.stopMs <= nowMs) || (now == null && next != null && next.startMs <= nowMs)
}

data class ProgrammeHit(val programme: ProgrammeEntity, val channel: ChannelEntity)

/** A channel row with the playlist it belongs to. */
data class PlaylistChannel(val channel: ChannelEntity, val playlist: PlaylistEntity)

/** A guide channel offered by "Assign guide". */
data class GuideChoice(val ref: String, val name: String, val xmltvId: String, val sourceName: String)
data class SearchResult(
    val channels: List<ChannelEntity>,
    /** On now and in the next 3 hours. */
    val programmes: List<ProgrammeHit>,
    /** Later this week. */
    val later: List<ProgrammeHit> = emptyList(),
    /** Already aired, on channels whose archive still has them (catch-up). */
    val archive: List<ProgrammeHit> = emptyList(),
)

class ChannelRepository(
    private val db: TiviateDatabase,
    private val clock: () -> Long = System::currentTimeMillis,
    /** The viewer's sort order for channels in a group (Settings → Playlists → Sort channels). */
    private val sortSetting: Flow<ChannelSort> = flowOf(ChannelSort.PLAYLIST),
    /** "Play a channel's repeats as its sources" (Settings): off by default, so every list keeps its rows. */
    private val repeatsAsSources: Flow<Boolean> = flowOf(false),
    /** "Tidier channel names" (Settings, off by default). */
    private val plainNames: Flow<Boolean> = flowOf(false),
    /** Settings → Playlists → Sort favorites (Reddit, r/Tiviate): "My order" keeps them as added or moved. */
    private val favoritesSort: Flow<ChannelSort> = flowOf(ChannelSort.MANUAL),
    /** "Show a channel's quality copies as one" (GitHub #202): the quality to play first as a rank, 0 = off. */
    private val qualityFirst: Flow<Int> = flowOf(0),
) {

    private suspend fun sort() = sortSetting.first()

    /** Favorites follow their own sort; every other list the channels' sort. */
    private fun isFavorites(category: Category) = category == Category.Favorites || category == Category.AllFavorites
    private suspend fun sortFor(category: Category) = if (isFavorites(category)) favoritesSort.first() else sort()

    /** The [position]th favourite (from 1) in the list's order: "Number favorites 1, 2, 3…" picks it with the number keys. */
    suspend fun favoriteAt(playlistId: Long, position: Int): ChannelEntity? = list(playlistId, Category.Favorites).getOrNull(position - 1)

    /** The channel at [place] (from 1) in [category], as listed: what a number picks where groups count from 1. */
    // Report 445: the whole group was read for one number (tens of thousands of rows on a big list: the box froze); one row now,
    // counted in the list as shown (repeats and quality copies folded, as zapping and placeOf count).
    suspend fun channelAt(playlistId: Long, category: Category, place: Int): ChannelEntity? =
        if (place < 1) null else orderedIds(playlistId, category, limit = 1, offset = place - 1).firstOrNull()?.let { db.channels().byId(it) }

    /** [channel]'s place (from 1) in [category]; null when it isn't listed there (opened from search, say). */
    suspend fun placeOf(playlistId: Long, category: Category, channel: ChannelEntity): Int? =
        orderedIds(playlistId, category).indexOf(channel.id).takeIf { it >= 0 }?.plus(1)

    suspend fun playlist(id: Long): PlaylistEntity? = db.playlists().get(id)

    fun groups(playlistId: Long): Flow<List<CategoryRow>> =
        db.channels().categories(playlistId).map { rows -> rows.filter { it.name != null } }.distinctUntilChanged()

    fun allGroups(playlistId: Long): Flow<List<GroupRow>> = db.channels().allGroups(playlistId).distinctUntilChanged()

    /** The viewer's own groups: the same in every playlist. */
    fun customGroups(): Flow<List<CustomGroupEntity>> = db.organise().customGroups()

    /** The own groups [playlistId]'s lists show (see the query). */
    fun customGroupsIn(playlistId: Long): Flow<List<CustomGroupEntity>> = db.organise().customGroupsIn(playlistId)

    /** Lists the viewer browses, where a channel's quality copies show as one; favourites, recents and own groups are their own picks. */
    private fun foldsQuality(category: Category) =
        category == Category.All || category is Category.Group || category == Category.AllChannels || category == Category.CatchUp

    @OptIn(ExperimentalCoroutinesApi::class)
    fun page(playlistId: Long, category: Category, includeHidden: Boolean = false): Flow<PagingData<ChannelEntity>> =
        combine(sortSetting.distinctUntilChanged(), favoritesSort.distinctUntilChanged(), repeatsAsSources.distinctUntilChanged(), qualityFirst.distinctUntilChanged()) { s, fav, fold, quality ->
            Triple(if (isFavorites(category)) fav else s, fold, quality)
        }
            .distinctUntilChanged().flatMapLatest { (sort, fold, quality) ->
            // With the setting on the viewer browses one row per channel: repeats of the same channel (multi-source
            // lists) stay out of the list and play as its extra sources. Favorites, recents and managers keep their rows.
            val folded = fold && !includeHidden && (category == Category.All || category is Category.Group)
            val qualityFold = if (!includeHidden && foldsQuality(category)) quality else 0
            if (qualityFold > 0) rankUnranked()
            val query = ChannelQuery.select(playlistId, category, sort, includeHidden = includeHidden, foldRepeats = folded, qualityFirst = qualityFold)
            val channelsOnly = (category == Category.All || category is Category.Group) && sort != ChannelSort.MOST_WATCHED
            Pager(PagingConfig(pageSize = 60, prefetchDistance = 40, enablePlaceholders = true, maxSize = 600, jumpThreshold = 180)) {
                // A history write every minute used to reload every open list (a stutter 5 s after each tune).
                if (channelsOnly) db.channels().pageChannelsRaw(query) else db.channels().pageRaw(query)
            }.flow
        }

    /** The group saved last; Catch-up only while a channel has an archive (an empty Catch-up kept the remote stuck, Reddit). */
    suspend fun restoreGroup(playlistId: Long, saved: String?): Category =
        Category.restore(saved).let { if (it == Category.CatchUp && !db.channels().hasCatchup(playlistId).first()) Category.All else it }

    /** Channels of [category] in list order (ids only), for zapping and positions. */
    // With the setting on, the browsing lists show one row per channel (repeats play as extra sources): zapping skips the repeats too.
    private suspend fun orderedIds(playlistId: Long, category: Category, limit: Int = 0, offset: Int = 0): List<Long> {
        val fold = repeatsAsSources.first() && (category == Category.All || category is Category.Group)
        val quality = if (foldsQuality(category)) qualityFirst.first() else 0
        return db.channels().idsRaw(ChannelQuery.select(playlistId, category, sortFor(category), columns = "c.id", foldRepeats = fold, qualityFirst = quality, limit = limit, offset = offset))
    }

    @Volatile private var ranked = false
    @Volatile private var indexRebuilt = false

    /** Rows synced before GitHub #202 get their quality family now, once, instead of at the next playlist update. */
    private suspend fun rankUnranked() {
        if (ranked) return
        ranked = true
        // A few thousand at a time: a whole 100 000-channel list of names doesn't fit a TV's memory.
        while (true) {
            val rows = db.channels().unranked(app.tiviate.data.db.DELETE_BATCH).map { r -> (r.originalName ?: r.name).let { Triple(r.id, QualityFamily.of(it), QualityFamily.rank(it)) } }
            if (rows.isEmpty()) break
            db.withTransaction { rows.forEach { (id, family, rank) -> db.channels().setQuality(id, family, rank) } }
        }
    }

    /** [QualityFamily]'s rules changed: every stored family is worked out again, in small writes ([rankUnranked] does it). */
    suspend fun forgetQuality() = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val sql = db.openHelper.writableDatabase
        val batch = app.tiviate.data.db.DELETE_BATCH
        while (sql.compileStatement("UPDATE channel SET qualityRank = 0 WHERE rowid IN (SELECT rowid FROM channel WHERE qualityRank != 0 LIMIT $batch)").use { it.executeUpdateDelete() } >= batch) Unit
        ranked = false
    }

    /** All channels of [category] in list order (managers and pickers). [limit] > 0: only the first rows, read as such (a whole 100 000-channel list doesn't fit a TV's memory; reports 463, 471). */
    suspend fun list(playlistId: Long, category: Category, includeHidden: Boolean = false, limit: Int = 0): List<ChannelEntity> =
        db.channels().listRaw(ChannelQuery.select(playlistId, category, sortFor(category), includeHidden = includeHidden, limit = limit))

    suspend fun first(playlistId: Long, category: Category): ChannelEntity? =
        orderedIds(playlistId, category).firstOrNull()?.let { db.channels().byId(it) }

    /** Next/previous channel within [category], wrapping around at the ends. */
    suspend fun neighbor(playlistId: Long, category: Category, current: ChannelEntity, forward: Boolean): ChannelEntity? {
        val ids = orderedIds(playlistId, category)
        if (ids.isEmpty()) return null
        val i = ids.indexOf(current.id)
        if (i < 0) return db.channels().byId(ids.first())
        return db.channels().byId(ids[Math.floorMod(i + if (forward) 1 else -1, ids.size)])
    }

    /** Index of [channel] inside [category]'s list, used to open the channel list on the playing channel. */
    suspend fun positionOf(playlistId: Long, category: Category, channel: ChannelEntity): Int =
        orderedIds(playlistId, category).indexOf(channel.id).coerceAtLeast(0)

    /** Is [channel] in [category]'s list? ([positionOf] says 0 for a channel that isn't.) */
    suspend fun contains(playlistId: Long, category: Category, channel: ChannelEntity): Boolean =
        channel.id in orderedIds(playlistId, category)

    // ---------------------------------------------------------------- organising

    suspend fun setHidden(playlistId: Long, keys: Collection<String>, hidden: Boolean) =
        chunkedIn(keys.toList()) { db.channels().setHidden(playlistId, it, hidden); emptyList<Unit>() }

    /** Each channel in its own playlist (an own group mixes playlists). */
    suspend fun setHidden(channels: List<ChannelEntity>, hidden: Boolean) =
        channels.groupBy({ it.playlistId }, { it.stableKey }).forEach { (playlistId, keys) -> setHidden(playlistId, keys, hidden) }

    suspend fun showAllChannels(playlistId: Long) = db.channels().showAll(playlistId)

    suspend fun setGroupHidden(playlistId: Long, group: String, hidden: Boolean) {
        val pref = db.organise().groupPref(playlistId, group) ?: GroupPrefEntity(playlistId, group)
        db.organise().putGroupPref(pref.copy(hidden = hidden))
    }

    suspend fun setGroupsHidden(playlistId: Long, groups: List<String>, hidden: Boolean) {
        for (g in groups) setGroupHidden(playlistId, g, hidden)
    }

    /** Own name for a group; null or blank restores the provider's name. */
    suspend fun renameGroup(playlistId: Long, group: String, displayName: String?) {
        val pref = db.organise().groupPref(playlistId, group) ?: GroupPrefEntity(playlistId, group)
        db.organise().putGroupPref(pref.copy(displayName = displayName?.trim()?.takeIf { it.isNotEmpty() }))
    }

    /** "Reset order" in Reorder channels: the playlist's order for [category] (All or a provider group). */
    suspend fun resetOrder(playlistId: Long, category: Category) {
        when (category) {
            Category.All -> db.channels().clearCustomSort(playlistId, null)
            is Category.Group -> db.channels().clearCustomSort(playlistId, category.name)
            else -> Unit
        }
    }

    /** "Reset order" in Manage groups: the playlist's group order again. */
    suspend fun resetGroupOrder(playlistId: Long) = db.withTransaction {
        db.organise().groupPrefs(playlistId).forEach { db.organise().putGroupPref(it.copy(position = null)) }
    }

    /** Groups in the viewer's order (names in the new order). */
    suspend fun reorderGroups(playlistId: Long, orderedNames: List<String>) = db.withTransaction {
        orderedNames.forEachIndexed { i, name ->
            val pref = db.organise().groupPref(playlistId, name) ?: GroupPrefEntity(playlistId, name)
            db.organise().putGroupPref(pref.copy(position = i))
        }
    }

    suspend fun renameChannel(channel: ChannelEntity, name: String) {
        val clean = name.trim().takeIf { it.isNotEmpty() } ?: return
        db.channels().setName(channel.id, clean, renamed = true)
    }

    /** Back to the playlist's name (cleaned by the names editor, if set). */
    suspend fun restoreChannelName(channel: ChannelEntity) {
        val p = db.playlists().get(channel.playlistId)
        val original = channel.originalName ?: channel.name
        val name = NameEditor.clean(original, NameEditor.parse(p?.namePrefixes), NameEditor.parse(p?.nameSuffixes), plainNames.first())
        db.channels().setName(channel.id, name, renamed = false)
    }

    /**
     * The viewer's own number for [channel] (an imd-tv idea, 0.7.4): kept through playlist updates and used by the
     * number keys. A channel that has the number gets [channel]'s old one; its name is returned, to say so.
     */
    suspend fun setNumber(channel: ChannelEntity, number: Int): String? = db.withTransaction {
        val other = db.channels().anyByNumber(channel.playlistId, number)?.takeIf { it.id != channel.id }
        other?.let { db.channels().setOwnNumber(it.id, channel.number) }
        db.channels().setOwnNumber(channel.id, number)
        other?.name
    }

    /**
     * "Reorder channels" inside [category]: [orderedKeys] is the new order of that list. Favorites
     * and custom groups store their own positions; groups and All share the channels' manual order.
     */
    /** Global favorites in the viewer's order, across playlists (playlist id, channel key); the rest follow as before. */
    suspend fun reorderGlobalFavorites(ordered: List<Pair<Long, String>>) = db.withTransaction {
        db.favorites().clearGlobalPositions()
        ordered.forEachIndexed { i, (playlistId, key) -> db.favorites().setGlobalPosition(playlistId, key, i) }
    }

    suspend fun reorder(playlistId: Long, category: Category, orderedKeys: List<String>) = db.withTransaction {
        when (category) {
            Category.Favorites -> orderedKeys.forEachIndexed { i, k -> db.favorites().setPosition(playlistId, k, i) }
            is Category.Custom -> orderedKeys.forEachIndexed { i, k -> db.organise().setMemberPosition(category.id, playlistId, k, i) }
            Category.Recent, Category.AllFavorites, Category.AllChannels, Category.AllRecent, Category.CatchUp -> Unit
            Category.All, is Category.Group -> {
                // Reuse the list's current sort keys so channels outside this list keep their places.
                val current = db.channels().listRaw(ChannelQuery.select(playlistId, category, ChannelSort.MANUAL, includeHidden = true))
                val slots = current.map { it.customSort ?: it.sortIndex }.sorted()
                val byKey = current.associateBy { it.stableKey }
                val ordered = orderedKeys.mapNotNull(byKey::get) + current.filter { it.stableKey !in orderedKeys.toSet() }
                ordered.forEachIndexed { i, ch -> db.channels().setCustomSort(ch.id, slots[i]) }
            }
        }
    }

    /** An own group's channels in the viewer's order, across playlists (playlist id, channel key). */
    suspend fun reorderCustomGroup(groupId: Long, ordered: List<Pair<Long, String>>) = db.withTransaction {
        ordered.forEachIndexed { i, (playlistId, key) -> db.organise().setMemberPosition(groupId, playlistId, key, i) }
    }

    suspend fun createCustomGroup(playlistId: Long, name: String): Long? {
        val clean = name.trim().takeIf { it.isNotEmpty() } ?: return null
        val next = db.organise().customGroups().first().size
        return db.organise().insertCustomGroup(CustomGroupEntity(playlistId = playlistId, name = clean, position = next))
    }

    suspend fun renameCustomGroup(groupId: Long, name: String) {
        val clean = name.trim().takeIf { it.isNotEmpty() } ?: return
        db.organise().customGroup(groupId)?.let { db.organise().updateCustomGroup(it.copy(name = clean)) }
    }

    suspend fun deleteCustomGroup(groupId: Long) = db.withTransaction {
        db.organise().clearMembers(groupId)
        db.organise().deleteCustomGroup(groupId)
    }

    /** [keys] of playlist [playlistId] join the group, after its channels (from any playlist). */
    suspend fun addToCustomGroup(groupId: Long, playlistId: Long, keys: List<String>) {
        var pos = db.organise().lastMemberPosition(groupId)
        db.organise().addMembers(keys.map { CustomGroupMemberEntity(groupId, playlistId, it, ++pos) })
    }

    suspend fun removeFromCustomGroup(groupId: Long, playlistId: Long, keys: List<String>) =
        chunkedIn(keys) { db.organise().removeMembers(groupId, playlistId, it); emptyList<Unit>() }

    /** The group's channels as (playlist id, channel key), in its order. */
    suspend fun customGroupMembers(groupId: Long): List<Pair<Long, String>> = db.organise().members(groupId).map { it.playlistId to it.stableKey }

    /** Guide link chosen by hand; null goes back to automatic matching at the next guide update. */
    /** Assign guide → No guide: the channel shows no guide and is never matched again (imd-tv idea, 0.7.4). */
    suspend fun noGuide(channel: ChannelEntity) = db.channels().setNoGuide(channel.id)

    suspend fun assignGuide(channel: ChannelEntity, epgRef: String?) {
        val logo = epgRef?.let { ref ->
            val (source, id) = ref.substringBefore(':').toLongOrNull() to ref.substringAfter(':')
            source?.let { db.epg().channels(it).firstOrNull { c -> c.xmltvId == id }?.iconUrl }
        }
        db.channels().setEpgOverride(channel.id, epgRef, logo)
    }

    /** Guide channels to choose from ("Assign guide"), matching [text] in their names or ids. */
    suspend fun guideChannels(playlistId: Long, text: String): List<GuideChoice> {
        val q = text.trim().lowercase()
        return db.epg().sourcesFor(playlistId).flatMap { src ->
            db.epg().channels(src.id).map { GuideChoice("${src.id}:${it.xmltvId}", it.displayNames.split(EpgChannelEntity.NAME_SEPARATOR).first(), it.xmltvId, src.name) }
        }.filter { q.isEmpty() || it.name.lowercase().contains(q) || it.xmltvId.lowercase().contains(q) }.take(200)
    }

    companion object {
        /** "Star  Sp!" → "star* sp*": every typed word as a prefix match. */
        fun ftsQuery(text: String): String? =
            text.lowercase().split(NON_WORD).filter { it.isNotEmpty() }.takeIf { it.isNotEmpty() }?.joinToString(" ") { "$it*" }

        private val NON_WORD = Regex("""[^\p{L}\p{N}]+""")
        private val MARKS = Regex("""\p{Mn}+""")
        private val NO_SPACES = setOf(Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA, Character.UnicodeScript.HANGUL)

        /** "ABC 新闻" → "%abc%新闻%" when it has Chinese, Japanese or Korean letters: their names run words together (discussion #141). */
        internal fun containsPattern(text: String): String? =
            text.takeIf { t -> t.codePoints().anyMatch { Character.UnicodeScript.of(it) in NO_SPACES } }
                ?.lowercase()?.split(NON_WORD)?.filter { it.isNotEmpty() }?.joinToString("%", "%", "%")

        /**
         * Report 480: [compact] (letters and digits, lower case) read along [name] with its spaces and marks taken out,
         * from the start of one of its words: "sportklub" in "Sport Klub 1", not "sport1" in "Eurosport 1".
         */
        internal fun compactFromWordStart(name: String, compact: String): Boolean {
            val letters = StringBuilder()
            val starts = ArrayList<Int>()
            var inWord = false
            for (ch in name.lowercase()) {
                val word = ch.isLetterOrDigit()
                if (word && !inWord) starts += letters.length
                if (word) letters.append(ch)
                inWord = word
            }
            return starts.any { letters.startsWith(compact, it) }
        }

        /** As the search index matches: every word typed starts a word of [name], whatever its case or accents. */
        internal fun nameMatches(name: String, text: String): Boolean {
            fun fold(s: String) = java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD).replace(MARKS, "")
            val words = fold(text).split(NON_WORD).filter { it.isNotEmpty() }
            val tokens = fold(name).split(NON_WORD)
            return words.isNotEmpty() && words.all { w -> tokens.any { it.startsWith(w) } }
        }
    }

    /** The same channel in the viewer's other playlists: the best copy per provider account, best first; never the channel's own account. */
    suspend fun elsewhere(channel: ChannelEntity): List<PlaylistChannel> {
        // Every other playlist, the same provider account's too: a viewer's three lists of one login hold the channel at other
        // links, and leaving them out left Sources and the switch on a failure with nothing (email, 27 Dec). The same link
        // twice is what isn't worth showing.
        val others = db.playlists().all().filter { it.enabled && it.id != channel.playlistId }.associateBy { it.id }
        val own = matchIds(channel)
        val ids = listOfNotNull(ChannelMatch.usable(own.tvgId), ChannelMatch.usable(own.guideId)).distinct()
        val pattern = NameNormalizer.words(own.name).takeIf { it.isNotEmpty() }?.joinToString("%", prefix = "%", postfix = "%")
        if (others.isEmpty() || (ids.isEmpty() && pattern == null)) return emptyList()
        return db.channels().sameChannelCandidates(others.keys.toList(), ids, pattern)
            .mapNotNull { c -> ChannelMatch.rank(own, matchIds(c))?.let { it to PlaylistChannel(c, others.getValue(c.playlistId)) } }
            .sortedWith(
                compareBy(
                    { it.first }, { !ChannelMatch.sameName(own.name, matchIds(it.second.channel).name) },
                    { it.second.playlist.sortIndex }, { it.second.playlist.id }, { it.second.channel.sortIndex },
                ),
            )
            .map { it.second }
            // A "+1" channel shows the programmes an hour later: not the same channel to switch to (it shares the guide id).
            .filter { it.channel.streamUrl != channel.streamUrl && timeShift(it.channel.originalName ?: it.channel.name) == timeShift(own.name) }
            .distinctBy { it.channel.streamUrl }
            .take(12) // shortcut: Sources lists at most 12 links from the other playlists; a count nobody's list came near
    }

    /**
     * The same channel's other streams inside its own playlist: its quality copies ("Show a channel's quality copies as one",
     * the best suited first), then its repeats ("Play a channel's repeats as its sources", list order, only rows that really match).
     */
    suspend fun siblingSources(channel: ChannelEntity): List<PlaylistChannel> {
        val playlist = db.playlists().get(channel.playlistId) ?: return emptyList()
        val quality = qualityFirst.first()
        val copies = if (quality > 0 && channel.qualityFamily != null) {
            db.channels().qualityCopies(channel.playlistId, channel.qualityFamily, channel.id).sortedByDescending { QualityFamily.fit(it.qualityRank, quality) }
        } else emptyList()
        val repeats = if (repeatsAsSources.first()) repeatsOf(channel) else emptyList()
        return (copies + repeats).filter { it.streamUrl != channel.streamUrl }.distinctBy { it.streamUrl }.map { PlaylistChannel(it, playlist) }
    }

    private suspend fun repeatsOf(channel: ChannelEntity): List<ChannelEntity> {
        val own = matchIds(channel)
        val ids = listOfNotNull(ChannelMatch.usable(own.tvgId), ChannelMatch.usable(own.guideId)).distinct()
        val pattern = NameNormalizer.words(own.name).takeIf { it.isNotEmpty() }?.joinToString("%", prefix = "%", postfix = "%")
        if (ids.isEmpty() && pattern == null) return emptyList()
        return db.channels().siblingCandidates(channel.playlistId, channel.id, ids, pattern).filter { ChannelMatch.rank(own, matchIds(it)) != null }
    }

    private val TIME_SHIFT = Regex("""(?<![\p{L}\p{N}])\+\s?(\d{1,2})(?!\p{N})""")
    private fun timeShift(name: String): String? = TIME_SHIFT.find(name)?.groupValues?.get(1)

    /** The provider's own ids and name ([ChannelEntity.name] may be the viewer's). */
    private fun matchIds(c: ChannelEntity) = ChannelMatch.Ids(c.tvgId, c.epgRef?.substringAfter(':'), c.originalName ?: c.name)

    suspend fun byKey(playlistId: Long, key: String) = db.channels().byKey(playlistId, key)
    fun observe(playlistId: Long, key: String): Flow<ChannelEntity?> = db.channels().observeByKey(playlistId, key)
    suspend fun byNumber(playlistId: Long, number: Int) = db.channels().byNumber(playlistId, number)

    fun favoriteKeys(playlistId: Long): Flow<Set<String>> = db.favorites().observeKeys(playlistId).map { it.toSet() }
    suspend fun toggleFavorite(playlistId: Long, key: String): Boolean = db.favorites().toggle(playlistId, key, clock())
    suspend fun recordWatch(playlistId: Long, key: String, watchedSec: Int, keep: Int = 50) = db.history().record(playlistId, key, clock(), watchedSec, keep)
    suspend fun lastWatched(playlistId: Long) = db.history().lastWatched(playlistId)

    /** Changes whenever a guide source swaps in a refresh (or is added or removed), or a channel's Guide time moves. */
    fun guideVersion(): Flow<Long> = combine(db.epg().observeSources(), guideShifts) { sources, shifts ->
        (sources.map { Triple(it.id, it.activeGeneration, it.timeOffsetMin) } to shifts).hashCode().toLong()
    }.distinctUntilChanged()

    /** Reddit (ex58): Guide time moves stored rows only, so the guide and now/next on screen are told to reload. */
    private val guideShifts = kotlinx.coroutines.flow.MutableStateFlow(0)

    private val sportsFinder = SportsFinder(db, clock) { guideVersion().first() }

    /** Sport on now and in the next 12 hours on the playlist's visible channels, from its guide. */
    suspend fun sports(playlistId: Long): SportsNow = sportsFinder.find(playlistId)

    /** Sports and Radar as last found, at once (null: not loaded yet); their screens then bring them up to date. */
    fun sportsPeek(playlistId: Long): SportsNow? = sportsFinder.peek(playlistId)
    fun radarPeek(playlistId: Long): RadarNow? = radarFinder.peek(playlistId)

    /**
     * Sports and Radar loaded in the background, from the guide on the device (no network), so their screens open at
     * once (a user: "they always load when I open them"). Each keeps what it found for a few minutes.
     */
    suspend fun warmSportsAndRadar(playlistId: Long, sports: Boolean, radar: Boolean) {
        // The owner: this must never make Tiviate lag. One at a time (a second ask while one runs is dropped), on one
        // thread of background priority (the picture, the remote and scrolling come first), and a no-op while the last
        // result is fresh.
        if (!warming.tryLock()) return
        try {
            runCatching { if (sports) sportsFinder.find(playlistId, warmThread) }
            runCatching { if (radar) radarFinder.find(playlistId, warmThread) }
        } finally {
            warming.unlock()
        }
    }

    private val warming = kotlinx.coroutines.sync.Mutex()
    private val warmThread by lazy {
        java.util.concurrent.Executors.newSingleThreadExecutor { r ->
            Thread({ runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }; r.run() }, "sports-radar-warm").apply { isDaemon = true }
        }.asCoroutineDispatcher()
    }

    private val radarFinder = RadarFinder(db, clock) { guideVersion().first() }

    /** Radar (GitHub #77): what just started and what starts soon on the playlist's visible channels, of one [kind] or all. */
    suspend fun radar(playlistId: Long, kind: app.tiviate.core.match.ProgrammeKind?): RadarNow = radarFinder.find(playlistId, kind)

    /** Every kind at once: the screen picks one with [RadarNow.of]. */
    suspend fun radar(playlistId: Long): RadarNow = radarFinder.find(playlistId)

    suspend fun programmesBetween(ref: String, fromMs: Long, toMs: Long) = db.epg().programmesFor(listOf(ref), fromMs, toMs)

    /** Current and next programme for each guide reference. */
    suspend fun nowNext(refs: List<String>, atMs: Long? = null): Map<String, NowNext> {
        val now = atMs ?: clock()
        val programmes = chunkedIn(refs.distinct()) { db.epg().programmesFor(it, now, now + 12 * 3_600_000L) }
        return programmes.groupBy { it.epgRef }.mapValues { (_, list) ->
            val current = list.firstOrNull { it.startMs <= now && it.stopMs > now }
            val next = list.firstOrNull { it.startMs >= (current?.stopMs ?: now) && it !== current }
            NowNext(current, next)
        }
    }

    /**
     * Channels whose name starts with the typed words, and programmes on now or in the next 3 hours. [channels]: the
     * channel part already found with [searchChannels] (the screen shows those first).
     */
    /** [others]: the other enabled playlists, searched after [playlistId] (Reddit, n8th8n: live TV in one, films in another). */
    /** [details] (discussion #176): the guide's descriptions too, for searches of 3 letters or more. */
    suspend fun search(
        playlistId: Long, text: String, favoritesFirst: Boolean = false, channels: List<ChannelEntity>? = null, others: List<Long> = emptyList(),
        details: Boolean = false,
    ): SearchResult {
        if (ftsQuery(text) == null) return SearchResult(emptyList(), emptyList())
        val found = channels ?: (listOf(playlistId) + others).flatMap { searchChannels(it, text, favoritesFirst) }
        return SearchResult(found, emptyList()).withProgrammes(listOf(playlistId) + others, text, details)
    }

    /** The channel part of [search]: an index lookup, quick on any list; the search screen shows it before the guide's part (GitHub #52). */
    suspend fun searchChannels(playlistId: Long, text: String, favoritesFirst: Boolean = false): List<ChannelEntity> {
        val fts = ftsQuery(text) ?: return emptyList()
        val containing = containsPattern(text)
        var found = if (containing != null) db.channels().searchContaining(playlistId, containing) else db.channels().search(playlistId, fts)
        // "Play a channel's repeats as its sources": search folds the repeats like the browsing lists do —
        // one row per channel, the repeats staying out (they remain extra sources of the row kept here).
        if (repeatsAsSources.first()) found = found.distinctBy { it.stableKey }
        // Report 441: "Sport Klub" for a channel written "SportKlub" (and "USA Network" for "USANetwork"): the words joined,
        // added to what the words found (report 480: a list with both spellings showed only one).
        val words = text.lowercase().split(NON_WORD).filter { it.isNotEmpty() }
        if (containing == null && words.size in 2..4) found = (found + db.channels().search(playlistId, words.joinToString("") + "*")).distinctBy { it.id }
        // Report 480: "Sportklub" for a channel written "Sport Klub": names with their spaces taken out. A scan, so only
        // when the index found little.
        val compact = words.joinToString("")
        if (containing == null && found.size < 5 && compact.length >= 4) {
            // From the start of a word, as the index matches: "Sport1" doesn't find "Eurosport 1".
            val more = db.channels().searchCompact(playlistId, compact, limit = 200).filter { compactFromWordStart(it.name, compact) }.take(50)
            found = (found + more).distinctBy { it.id }
        }
        // shortcut: only an index that finds nothing is checked; one missing some channels isn't noticed. Rebuilt once a run at
        // most: on a big list each rebuild held the database, and the screens waited on it (report 440).
        if (found.isEmpty() && containing == null && !indexRebuilt && db.channels().visibleNames(playlistId).any { nameMatches(it, text) }) {
            indexRebuilt = true
            // The index missed channels that are there (GitHub #52: a TV found nothing for "ТНТ"): it is built again.
            EventLog.problem("Search", "the index missed channels, rebuilding it")
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { db.openHelper.writableDatabase.execSQL("INSERT INTO channel_fts(channel_fts) VALUES('rebuild')") }
            found = db.channels().search(playlistId, fts)
        }
        // "Show a channel's quality copies as one": the copy that best suits the quality to play first, in its place.
        val quality = qualityFirst.first()
        if (quality > 0) {
            val kept = found.filter { it.qualityFamily != null }.groupBy { it.qualityFamily }
                .mapValues { (_, copies) -> copies.maxWith(compareBy<ChannelEntity> { QualityFamily.fit(it.qualityRank, quality) }.thenByDescending { it.sortIndex }.thenByDescending { it.id }) }
            found = found.filter { it.qualityFamily == null || kept[it.qualityFamily] === it }
        }
        // "Favorites first in search" (Settings): a stable sort keeps the match order within each part.
        return if (!favoritesFirst) found else db.favorites().observeKeys(playlistId).first().toSet().let { favs -> found.sortedByDescending { it.stableKey in favs } }
    }

    /** The guide's part of [search]: programmes on now, later this week, and in the archive. */
    private suspend fun SearchResult.withProgrammes(playlistIds: List<Long>, text: String, details: Boolean = false): SearchResult {
        val now = clock()
        val q = text.trim()
        val soon = now + 3 * 3_600_000L
        val day = 86_400_000L
        // One pass over the guide, nearest to now first: three passes took 15 s on a TV with big guides (GitHub #52), and
        // the past part took the week's oldest airings, so the latest could be left out.
        val found = db.epg().searchProgrammes(playlistIds, q, now - 7 * day, now + 7 * day, now, limit = 400, details = details && q.length >= 3)
        val programmes = found.filter { it.stopMs > now && it.startMs < soon }.sortedBy { it.startMs }.take(60)
        val later = found.filter { it.startMs >= soon }.sortedBy { it.startMs }.take(60)
        val past = found.filter { it.stopMs <= now }
        // The first playlist's channel wins when several have the programme.
        val byRef = chunkedIn((programmes + later + past).map { it.epgRef }.distinct()) { refs -> playlistIds.flatMap { db.channels().byEpgRefs(it, refs) } }
            .groupBy { it.epgRef }
        // Hidden channels and hidden groups stay out of search, as they do everywhere else (byEpgRefs has visible ones only).
        fun hits(list: List<ProgrammeEntity>) = list.mapNotNull { p -> byRef[p.epgRef]?.firstOrNull()?.let { ProgrammeHit(p, it) } }
        val archive = hits(past).filter { h ->
            app.tiviate.core.catchup.Catchup.available(h.channel.catchupType, h.channel.catchupSource, h.channel.catchupDays, h.programme.startMs, h.programme.stopMs, now)
        }.sortedByDescending { it.programme.startMs }.take(40)
        return SearchResult(channels, hits(programmes), hits(later), archive)
    }

    /** Moves a guide source's times by whole minutes (a guide in the wrong time zone); shows at once. */
    suspend fun setEpgOffset(sourceId: Long, minutes: Int) = db.withTransaction {
        val source = db.epg().source(sourceId) ?: return@withTransaction
        val next = minutes.coerceIn(-12 * 60, 14 * 60)
        if (next == source.timeOffsetMin) return@withTransaction
        db.epg().shiftProgrammes(sourceId, (next - source.timeOffsetMin) * 60_000L)
        db.epg().updateSource(source.copy(timeOffsetMin = next))
    }

    /** Guide time for one guide channel ([epgRef]): its stored programmes move by the change; the next guide update keeps it. */
    suspend fun shiftGuide(epgRef: String, fromMinutes: Int, toMinutes: Int) {
        if (fromMinutes == toMinutes) return
        db.epg().shiftProgrammesOf(epgRef, (toMinutes - fromMinutes) * 60_000L)
        guideShifts.value++
    }

    /** Programmes for the guide grid window. */
    suspend fun programmes(refs: List<String>, fromMs: Long, toMs: Long): Map<String, List<ProgrammeEntity>> =
        chunkedIn(refs.distinct()) { db.epg().programmesFor(it, fromMs, toMs) }.groupBy { it.epgRef }
}
