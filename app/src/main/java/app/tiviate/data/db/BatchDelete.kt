package app.tiviate.data.db

/** Rows per write when a playlist's channels, films or a guide's programmes go. */
const val DELETE_BATCH = 5_000

/**
 * Deletes [table]'s rows where [column] = [value], [DELETE_BATCH] per write, so other writes (adding a playlist, a guide
 * update) get in between. One write for a 780 000-channel playlist held the database for minutes, and closing Tiviate
 * meanwhile rolled the whole delete back (GitHub #217). Room's invalidation picks the changes up at its next transaction.
 */
fun TiviateDatabase.deleteInBatches(table: String, column: String, value: Long) = deleteWhere(table, "`$column` = ?", value)

/** The same for what an update no longer has: [playlistId]'s rows of earlier updates (thousands when its films leave Live TV). */
fun TiviateDatabase.deleteStaleInBatches(table: String, playlistId: Long, keepStamp: Long) = deleteWhere(table, "playlistId = ? AND syncStamp != ?", playlistId, keepStamp)

private fun TiviateDatabase.deleteWhere(table: String, where: String, vararg values: Long) {
    val sql = openHelper.writableDatabase
    while (true) {
        val n = sql.compileStatement("DELETE FROM `$table` WHERE rowid IN (SELECT rowid FROM `$table` WHERE $where LIMIT $DELETE_BATCH)")
            .use { s -> values.forEachIndexed { i, v -> s.bindLong(i + 1, v) }; s.executeUpdateDelete() }
        if (n < DELETE_BATCH) break
    }
}
