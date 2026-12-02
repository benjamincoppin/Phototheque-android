package fr.phototheque.app

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri

data class QueueItem(
    val mediaId: Long,
    val uri: Uri,
    val name: String,
    val mime: String,
    val size: Long,
    val takenMs: Long,
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val tagIds: String,
    val folderIds: String,
    val state: String,
    val serverId: Int,
    val error: String?,
    val faces: String = "",
)

/** Mémoire locale : éléments déjà triés et file d'envoi. */
class LocalDb private constructor(ctx: Context) : SQLiteOpenHelper(ctx, "phototri.db", null, 2) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE decided (media_id INTEGER PRIMARY KEY, status TEXT NOT NULL, at INTEGER NOT NULL)")
        db.execSQL(
            "CREATE TABLE queue (media_id INTEGER PRIMARY KEY, uri TEXT NOT NULL, name TEXT NOT NULL, mime TEXT NOT NULL, size INTEGER NOT NULL, " +
                "taken INTEGER NOT NULL, duration INTEGER NOT NULL, width INTEGER NOT NULL, height INTEGER NOT NULL, tags TEXT NOT NULL, folders TEXT NOT NULL, " +
                "state TEXT NOT NULL, server_id INTEGER NOT NULL DEFAULT 0, error TEXT, deleted INTEGER NOT NULL DEFAULT 0, at INTEGER NOT NULL, " +
                "faces TEXT NOT NULL DEFAULT '')"
        )
        createAnalysis(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE queue ADD COLUMN faces TEXT NOT NULL DEFAULT ''")
            createAnalysis(db)
        }
    }

    /** Résultats de l'analyse des visages, pour ne jamais analyser deux fois la même photo. */
    private fun createAnalysis(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS analysis (media_id INTEGER PRIMARY KEY, result TEXT NOT NULL, at INTEGER NOT NULL)")
    }

    fun analysisFor(ids: Collection<Long>): HashMap<Long, String> {
        val out = HashMap<Long, String>()
        if (ids.isEmpty()) return out
        ids.chunked(500).forEach { part ->
            readableDatabase.rawQuery("SELECT media_id, result FROM analysis WHERE media_id IN (" + part.joinToString(",") + ")", null).use { c ->
                while (c.moveToNext()) out[c.getLong(0)] = c.getString(1)
            }
        }
        return out
    }

    fun saveAnalysis(id: Long, result: String) {
        writableDatabase.insertWithOnConflict("analysis", null, ContentValues().apply {
            put("media_id", id); put("result", result); put("at", System.currentTimeMillis())
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun decidedIds(): HashSet<Long> {
        val set = HashSet<Long>()
        readableDatabase.rawQuery("SELECT media_id FROM decided", null).use { c -> while (c.moveToNext()) set.add(c.getLong(0)) }
        return set
    }

    fun keep(m: MediaItem, tagIds: List<Int>, folderIds: List<Int>, faces: String = "") {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.insertWithOnConflict("decided", null, ContentValues().apply {
                put("media_id", m.id); put("status", "keep"); put("at", System.currentTimeMillis())
            }, SQLiteDatabase.CONFLICT_REPLACE)
            db.insertWithOnConflict("queue", null, ContentValues().apply {
                put("media_id", m.id); put("uri", m.uri.toString()); put("name", m.name); put("mime", m.mime); put("size", m.size)
                put("taken", m.takenMs); put("duration", m.durationMs); put("width", m.width); put("height", m.height)
                put("tags", tagIds.joinToString(",")); put("folders", folderIds.joinToString(",")); put("faces", faces)
                put("state", "pending"); put("at", System.currentTimeMillis())
            }, SQLiteDatabase.CONFLICT_REPLACE)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun ignore(id: Long) {
        writableDatabase.insertWithOnConflict("decided", null, ContentValues().apply {
            put("media_id", id); put("status", "ignore"); put("at", System.currentTimeMillis())
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun undo(id: Long) {
        writableDatabase.delete("decided", "media_id = ?", arrayOf(id.toString()))
        writableDatabase.delete("queue", "media_id = ? AND state <> 'done'", arrayOf(id.toString()))
    }

    fun pending(): List<QueueItem> {
        val out = ArrayList<QueueItem>()
        readableDatabase.rawQuery("SELECT media_id, uri, name, mime, size, taken, duration, width, height, tags, folders, state, server_id, error, faces FROM queue WHERE state <> 'done' ORDER BY taken", null).use { c ->
            while (c.moveToNext()) {
                out.add(
                    QueueItem(
                        c.getLong(0), Uri.parse(c.getString(1)), c.getString(2), c.getString(3), c.getLong(4), c.getLong(5), c.getLong(6),
                        c.getInt(7), c.getInt(8), c.getString(9), c.getString(10), c.getString(11), c.getInt(12), c.getString(13), c.getString(14) ?: ""
                    )
                )
            }
        }
        return out
    }

    fun pendingCount(): Int =
        readableDatabase.rawQuery("SELECT COUNT(*) FROM queue WHERE state <> 'done'", null).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }

    fun markDone(id: Long, serverId: Int) {
        writableDatabase.update("queue", ContentValues().apply { put("state", "done"); put("server_id", serverId); putNull("error") }, "media_id = ?", arrayOf(id.toString()))
    }

    fun markError(id: Long, msg: String) {
        writableDatabase.update("queue", ContentValues().apply { put("state", "error"); put("error", msg.take(300)) }, "media_id = ?", arrayOf(id.toString()))
    }

    /** Éléments envoyés mais encore présents sur le téléphone. */
    fun uploadedNotDeleted(): List<Pair<Long, Uri>> {
        val out = ArrayList<Pair<Long, Uri>>()
        readableDatabase.rawQuery("SELECT media_id, uri FROM queue WHERE state = 'done' AND deleted = 0", null).use { c ->
            while (c.moveToNext()) out.add(c.getLong(0) to Uri.parse(c.getString(1)))
        }
        return out
    }

    fun markDeleted(ids: List<Long>) {
        val db = writableDatabase
        for (id in ids) db.update("queue", ContentValues().apply { put("deleted", 1) }, "media_id = ?", arrayOf(id.toString()))
    }

    fun sentIds(): HashSet<Long> {
        val set = HashSet<Long>()
        readableDatabase.rawQuery("SELECT media_id FROM queue WHERE state = 'done'", null).use { c -> while (c.moveToNext()) set.add(c.getLong(0)) }
        return set
    }

    fun forgetIgnored() {
        writableDatabase.delete("decided", "status = 'ignore'", null)
    }

    companion object {
        @Volatile private var inst: LocalDb? = null
        fun get(ctx: Context): LocalDb = inst ?: synchronized(this) { inst ?: LocalDb(ctx.applicationContext).also { inst = it } }
    }
}
