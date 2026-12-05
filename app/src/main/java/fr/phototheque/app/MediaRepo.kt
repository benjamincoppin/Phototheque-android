package fr.phototheque.app

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Size
import androidx.core.content.ContextCompat
import java.io.ByteArrayOutputStream

data class MediaItem(
    val id: Long,
    val uri: Uri,
    val name: String,
    val mime: String,
    val size: Long,
    val takenMs: Long,
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val isVideo: Boolean,
)

/** Lecture de la galerie du téléphone (MediaStore). */
object MediaRepo {

    fun mediaPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= 33) {
            arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.ACCESS_MEDIA_LOCATION)
        } else {
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.ACCESS_MEDIA_LOCATION)
        }

    fun hasMediaAccess(ctx: Context): Boolean {
        fun ok(p: String) = ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED
        return if (Build.VERSION.SDK_INT >= 33) {
            ok(Manifest.permission.READ_MEDIA_IMAGES) || (Build.VERSION.SDK_INT >= 34 && ok(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED))
        } else ok(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    fun hasFullAccess(ctx: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 33) ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED
        else hasMediaAccess(ctx)

    /** Photos et vidéos ajoutées depuis la date de départ et pas encore triées, de la plus ancienne à la plus récente. */
    fun newItems(ctx: Context): List<MediaItem> {
        if (!hasMediaAccess(ctx)) return emptyList()
        if (Prefs.baselineSec < 0) Prefs.baselineSec = startOfToday()
        val decided = LocalDb.get(ctx).decidedIds()
        val out = ArrayList<MediaItem>()
        out += query(ctx, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, false, decided, Prefs.baselineSec)
        if (Prefs.includeVideos) out += query(ctx, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, decided, Prefs.baselineSec)
        out.sortBy { it.takenMs }
        return out
    }

    /** Toute la galerie du téléphone, de la plus récente à la plus ancienne (pour la sélection manuelle). */
    fun allItems(ctx: Context): List<MediaItem> {
        if (!hasMediaAccess(ctx)) return emptyList()
        val out = ArrayList<MediaItem>()
        out += query(ctx, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, false, emptySet(), 0L)
        if (Prefs.includeVideos) out += query(ctx, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, emptySet(), 0L)
        out.sortByDescending { it.takenMs }
        return out
    }

    /** Éléments choisis, dans l'ordre donné. */
    fun byIds(ctx: Context, ids: LongArray): List<MediaItem> {
        val wanted = ids.toHashSet()
        val found = HashMap<Long, MediaItem>()
        for (m in query(ctx, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, false, emptySet(), 0L)) if (m.id in wanted) found[m.id] = m
        for (m in query(ctx, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, emptySet(), 0L)) if (m.id in wanted) found[m.id] = m
        return ids.toList().mapNotNull { found[it] }
    }

    fun countNew(ctx: Context): Int = try { newItems(ctx).size } catch (e: Exception) { 0 }

    private fun query(ctx: Context, collection: Uri, video: Boolean, decided: Set<Long>, since: Long): List<MediaItem> {
        val cols = mutableListOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_TAKEN,
            MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.MediaColumns.WIDTH,
            MediaStore.MediaColumns.HEIGHT,
        )
        if (video) cols += MediaStore.MediaColumns.DURATION
        val out = ArrayList<MediaItem>()
        ctx.contentResolver.query(
            collection, cols.toTypedArray(),
            "${MediaStore.MediaColumns.DATE_ADDED} >= ? AND ${MediaStore.MediaColumns.SIZE} > 0",
            arrayOf(since.toString()),
            "${MediaStore.MediaColumns.DATE_ADDED} ASC"
        )?.use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                if (id in decided) continue
                val added = c.getLong(5) * 1000L
                val taken = if (c.isNull(4)) added else c.getLong(4).takeIf { it > 0 } ?: added
                out.add(
                    MediaItem(
                        id = id,
                        uri = ContentUris.withAppendedId(collection, id),
                        name = c.getString(1) ?: "fichier_$id",
                        mime = c.getString(2) ?: (if (video) "video/mp4" else "image/jpeg"),
                        size = c.getLong(3),
                        takenMs = taken,
                        durationMs = if (video && !c.isNull(8)) c.getLong(8) else 0L,
                        width = if (c.isNull(6)) 0 else c.getInt(6),
                        height = if (c.isNull(7)) 0 else c.getInt(7),
                        isVideo = video,
                    )
                )
            }
        }
        return out
    }

    fun thumbnail(ctx: Context, uri: Uri, px: Int): Bitmap? = try {
        ctx.contentResolver.loadThumbnail(uri, Size(px, px), null)
    } catch (e: Exception) {
        null
    }

    /**
     * Photo décodée en taille réduite (côté le plus long ≤ maxSide), orientation et HEIC compris.
     * loadThumbnail renvoie parfois des images minuscules : on décode nous-mêmes les photos.
     */
    fun decodeScaled(ctx: Context, uri: Uri, maxSide: Int, isVideo: Boolean = false): Bitmap? {
        if (!isVideo) {
            try {
                val src = android.graphics.ImageDecoder.createSource(ctx.contentResolver, uri)
                val bmp = android.graphics.ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
                    val w = info.size.width
                    val h = info.size.height
                    val r = minOf(1.0, maxSide.toDouble() / maxOf(w, h))
                    if (r < 1.0) decoder.setTargetSize(maxOf(1, (w * r).toInt()), maxOf(1, (h * r).toInt()))
                    decoder.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
                }
                return bmp
            } catch (_: Exception) { /* repli sur la miniature système */ }
        } else {
            videoFrame(ctx, uri, maxSide)?.let { return it }
        }
        return thumbnail(ctx, uri, maxSide)
    }

    /** Image extraite d'une vidéo (vers 1 s), orientation comprise. */
    fun videoFrame(ctx: Context, uri: Uri, maxSide: Int): Bitmap? {
        val r = android.media.MediaMetadataRetriever()
        return try {
            r.setDataSource(ctx, uri)
            val dur = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val at = if (dur > 2000) 1_000_000L else 0L
            r.getScaledFrameAtTime(at, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC, maxSide, maxSide)
                ?: r.getFrameAtTime(at)
        } catch (_: Exception) { null } finally { try { r.release() } catch (_: Exception) { } }
    }

    /** Largeur et hauteur affichées d'une vidéo (rotation comprise). */
    fun videoSize(ctx: Context, uri: Uri): Pair<Int, Int>? {
        val r = android.media.MediaMetadataRetriever()
        return try {
            r.setDataSource(ctx, uri)
            val w = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: return null
            val h = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: return null
            val rot = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            if (rot == 90 || rot == 270) h to w else w to h
        } catch (_: Exception) { null } finally { try { r.release() } catch (_: Exception) { } }
    }

    fun jpeg(bmp: Bitmap?, quality: Int = 82): ByteArray? {
        if (bmp == null) return null
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, quality, out)
        return out.toByteArray()
    }

    fun startOfToday(): Long {
        val cal = java.util.Calendar.getInstance()
        cal.set(java.util.Calendar.HOUR_OF_DAY, 0)
        cal.set(java.util.Calendar.MINUTE, 0)
        cal.set(java.util.Calendar.SECOND, 0)
        cal.set(java.util.Calendar.MILLISECOND, 0)
        return cal.timeInMillis / 1000L
    }
}
