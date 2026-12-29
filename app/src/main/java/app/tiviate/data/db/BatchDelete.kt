package app.tiviate.data.db

/** Rows per write when a playlist's channels, films or a guide's programmes go. */
const val DELETE_BATCH = 5_000

/**
 * Deletes [table]'s rows where [column] = [value], [DELETE_BATCH] per write, so other writes (adding a playlist, a guide
 * update) get in between. One write for a 780 000-channel playlist held the database for minutes, and closing Tiviate
 * meanwhile rolled the whole delete back (GitHub #217). Room's invalidation picks the changes up at its next transaction.
 */
fun TiviateDatabase.deleteInBatches(table: String, column: String, value: Long) {
    val sql = openHelper.writableDatabase
    while (true) {
        val n = sql.compileStatement("DELETE FROM `$table` WHERE rowid IN (SELECT rowid FROM `$table` WHERE `$column` = ? LIMIT $DELETE_BATCH)")
            .use { it.bindLong(1, value); it.executeUpdateDelete() }
        if (n < DELETE_BATCH) break
    }
}
