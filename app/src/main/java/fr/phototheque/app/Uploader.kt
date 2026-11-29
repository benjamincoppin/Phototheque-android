package fr.phototheque.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.UUID
import kotlin.math.ceil

/** Envoi d'un élément au serveur, découpé en morceaux (reprise par morceau en cas de coupure). */
object Uploader {

    fun isUnmetered(ctx: Context): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    fun isOnline(ctx: Context): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun originalUri(ctx: Context, item: QueueItem): Uri {
        val canLocate = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED
        return if (canLocate && item.mime.startsWith("image/")) {
            try { MediaStore.setRequireOriginal(item.uri) } catch (e: Exception) { item.uri }
        } else item.uri
    }

    private fun readFully(input: InputStream, buf: ByteArray): Int {
        var total = 0
        while (total < buf.size) {
            val n = input.read(buf, total, buf.size - total)
            if (n < 0) break
            total += n
        }
        return total
    }

    private suspend fun <T> retry(times: Int, block: () -> T): T {
        var last: Exception? = null
        repeat(times) { attempt ->
            try {
                return block()
            } catch (e: ApiException) {
                if (e.code in 400..499 && e.code != 408 && e.code != 429) throw e
                last = e
            } catch (e: Exception) {
                last = e
            }
            delay(1500L * (attempt + 1))
        }
        throw last ?: ApiException("Échec de l’envoi")
    }

    /** Envoie un élément ; retourne l'identifiant sur le serveur. */
    suspend fun upload(ctx: Context, item: QueueItem, progress: (Float) -> Unit): Int = withContext(Dispatchers.IO) {
        val cr = ctx.contentResolver
        val src = originalUri(ctx, item)
        val length = cr.openAssetFileDescriptor(src, "r")?.use { it.length }?.takeIf { it > 0 } ?: item.size
        val chunk = Prefs.maxChunk.coerceIn(256 * 1024, 8 * 1024 * 1024)
        val total = maxOf(1, ceil(length.toDouble() / chunk).toInt())
        val uploadId = "a" + item.mediaId + "_" + UUID.randomUUID().toString().replace("-", "").take(12)

        val input = cr.openInputStream(src) ?: throw ApiException("Fichier introuvable sur le téléphone (supprimé ?)")
        var sent = 0
        input.use { ins ->
            val buf = ByteArray(chunk)
            var index = 0
            while (index < total) {
                val n = readFully(ins, buf)
                if (n <= 0) break
                val bytes = if (n == buf.size) buf.copyOf() else buf.copyOf(n)
                val i = index
                retry(4) {
                    Api.multipart(
                        "/upload/chunk",
                        mapOf("upload_id" to uploadId, "index" to i.toString(), "total" to total.toString()),
                        listOf(FilePart("chunk", "chunk.bin", "application/octet-stream", bytes))
                    )
                }
                index++
                sent = index
                progress(index.toFloat() / (total + 1))
            }
        }
        if (sent == 0) throw ApiException("Fichier vide")

        val thumb = MediaRepo.jpeg(MediaRepo.thumbnail(ctx, item.uri, 480), 78)
        val preview = MediaRepo.jpeg(MediaRepo.thumbnail(ctx, item.uri, 1600), 84)
        val files = ArrayList<FilePart>()
        if (thumb != null) files.add(FilePart("thumb", "thumb.jpg", "image/jpeg", thumb))
        if (preview != null) files.add(FilePart("preview", "preview.jpg", "image/jpeg", preview))
        val local = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(java.util.Date(item.takenMs))
        val fields = mapOf(
            "upload_id" to uploadId,
            "total" to sent.toString(),
            "original_name" to item.name,
            "mime" to item.mime,
            "taken_at" to local,
            "width" to item.width.toString(),
            "height" to item.height.toString(),
            "duration_ms" to item.durationMs.toString(),
            "folder_ids" to item.folderIds,
            "tag_ids" to item.tagIds,
        )
        val res = retry(3) { Api.multipart("/upload/finish", fields, files) }
        progress(1f)
        res.getInt("id")
    }
}
