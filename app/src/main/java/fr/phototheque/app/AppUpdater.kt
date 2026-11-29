package fr.phototheque.app

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.widget.Toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class UpdateInfo(val versionCode: Int, val label: String, val apkUrl: String, val size: Long, val notes: String)

/**
 * Mise à jour intégrée : l'appli lit la dernière version publiée sur GitHub (compilée automatiquement),
 * la télécharge et l'installe elle-même. Le numéro de compilation sert de numéro de version.
 */
object AppUpdater {
    private const val LATEST = "https://api.github.com/repos/benjamincoppin/Phototheque-android/releases/latest"
    private const val PREFS = "updates"

    fun currentLabel(): String = BuildConfig.VERSION_NAME + " (build " + BuildConfig.VERSION_CODE + ")"

    suspend fun check(): UpdateInfo? = withContext(Dispatchers.IO) {
        val c = URL(LATEST).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 30_000
        c.setRequestProperty("Accept", "application/vnd.github+json")
        c.setRequestProperty("User-Agent", "Phototheque-Android")
        val code = c.responseCode
        if (code != 200) {
            c.disconnect()
            throw ApiException("GitHub ne répond pas ($code). Réessaie plus tard.", code)
        }
        val j = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
        c.disconnect()
        val tag = j.optString("tag_name")
        val build = Regex("(\\d+)$").find(tag)?.groupValues?.get(1)?.toIntOrNull() ?: return@withContext null
        val assets = j.optJSONArray("assets") ?: return@withContext null
        var url = ""
        var size = 0L
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            if (a.optString("name").endsWith(".apk")) {
                url = a.optString("browser_download_url")
                size = a.optLong("size")
                break
            }
        }
        if (url.isEmpty() || build <= BuildConfig.VERSION_CODE) return@withContext null
        UpdateInfo(build, "build $build", url, size, j.optString("body"))
    }

    /** Vérification automatique, au plus une fois toutes les 12 heures. */
    fun shouldAutoCheck(ctx: Context): Boolean {
        val sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val last = sp.getLong("last_check", 0L)
        if (System.currentTimeMillis() - last < 12 * 3_600_000L) return false
        sp.edit().putLong("last_check", System.currentTimeMillis()).apply()
        return true
    }

    suspend fun download(ctx: Context, info: UpdateInfo, progress: (Float) -> Unit): File = withContext(Dispatchers.IO) {
        val dir = File(ctx.cacheDir, "updates").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val out = File(dir, "Phototheque-${info.versionCode}.apk")
        val c = URL(info.apkUrl).openConnection() as HttpURLConnection
        c.instanceFollowRedirects = true
        c.connectTimeout = 20_000
        c.readTimeout = 60_000
        c.setRequestProperty("User-Agent", "Phototheque-Android")
        if (c.responseCode != 200) throw ApiException("Téléchargement impossible (${c.responseCode}).", c.responseCode)
        val total = if (c.contentLengthLong > 0) c.contentLengthLong else info.size
        var read = 0L
        c.inputStream.use { input ->
            out.outputStream().use { o ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    o.write(buf, 0, n)
                    read += n
                    if (total > 0) progress(read.toFloat() / total)
                }
            }
        }
        c.disconnect()
        if (out.length() < 100_000) throw ApiException("Fichier téléchargé incomplet.")
        out
    }

    fun canInstall(ctx: Context): Boolean = ctx.packageManager.canRequestPackageInstalls()

    /** Installe l'APK. Android peut demander une confirmation ; sur Android 12+, les mises à jour suivantes peuvent s'installer sans. */
    fun install(ctx: Context, apk: File) {
        val installer = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(ctx.packageName)
        if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            apk.inputStream().use { input ->
                session.openWrite("phototheque.apk", 0, apk.length()).use { out ->
                    input.copyTo(out)
                    session.fsync(out)
                }
            }
            val intent = Intent(ctx, InstallReceiver::class.java)
            val pi = PendingIntent.getBroadcast(ctx, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
            session.commit(pi.intentSender)
        }
    }
}

/** Reçoit le résultat de l'installation ; affiche la demande de confirmation d'Android si nécessaire. */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                else intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                confirm?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (confirm != null) context.startActivity(confirm)
            }
            PackageInstaller.STATUS_SUCCESS -> { /* l'appli redémarre sur la nouvelle version */ }
            else -> {
                val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "inconnue"
                Toast.makeText(context, "Mise à jour non installée : $msg", Toast.LENGTH_LONG).show()
            }
        }
    }
}
