package app.tiviate.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        PlaylistEntity::class, ChannelEntity::class, ChannelFts::class, FavoriteEntity::class,
        HistoryEntity::class, EpgSourceEntity::class, EpgChannelEntity::class, ProgrammeEntity::class,
        GroupPrefEntity::class, CustomGroupEntity::class, CustomGroupMemberEntity::class,
        MovieEntity::class, SeriesEntity::class, WatchProgressEntity::class, RecordingEntity::class,
        VodMarkEntity::class, TitlePrefEntity::class, MetaCacheEntity::class, ProfileEntity::class, KidsGroupEntity::class,
        ListEpisodeEntity::class,
    ],
    version = 15,
    exportSchema = true,
)
abstract class TiviateDatabase : RoomDatabase() {
    abstract fun playlists(): PlaylistDao
    abstract fun channels(): ChannelDao
    abstract fun favorites(): FavoriteDao
    abstract fun history(): HistoryDao
    abstract fun epg(): EpgDao
    abstract fun organise(): OrganiseDao
    abstract fun vod(): VodDao
    abstract fun recordings(): RecordingDao
    abstract fun profiles(): ProfileDao

    companion object {
        fun create(context: Context): TiviateDatabase =
            Room.databaseBuilder(context, TiviateDatabase::class.java, "tiviate.db")
                .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                .openHelperFactory(DamageGuard(context.applicationContext))
                .addMigrations(*Migrations.ALL)
                // Only a downgrade (older app over newer data) may start fresh; upgrades always migrate.
                .fallbackToDestructiveMigrationOnDowngrade(dropAllTables = true)
                .build()
    }
}
