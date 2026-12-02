package fr.phototheque.app

import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

class ApiException(message: String, val code: Int = 0) : IOException(message)

data class NamedItem(val id: Int, val name: String, val color: String = "", val kind: String = "person")

data class Album(val id: Int, val name: String, val isFolder: Boolean, val kind: String, val color: String, val count: Int, val cover: Int?)

data class Meta(val folders: List<NamedItem>, val tags: List<NamedItem>)

class FilePart(val field: String, val filename: String, val mime: String, val bytes: ByteArray)

/** Appels au serveur de la Photothèque (PHP sur o2switch). */
object Api {

    fun normalizeUrl(input: String): String {
        var u = input.trim().trimEnd('/')
        if (u.isNotEmpty() && !u.startsWith("http://") && !u.startsWith("https://")) u = "https://$u"
        return u
    }

    private fun open(base: String, path: String, method: String, auth: Boolean): HttpURLConnection {
        val c = URL(base + "/api" + path).openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = 20_000
        c.readTimeout = 120_000
        c.setRequestProperty("Accept", "application/json")
        c.setRequestProperty("User-Agent", "Phototheque-Android/" + BuildConfig.VERSION_NAME)
        if (auth) c.setRequestProperty("Authorization", "Bearer " + Prefs.token)
        return c
    }

    private fun readJson(c: HttpURLConnection): JSONObject {
        val code = c.responseCode
        val stream = if (code in 200..299) c.inputStream else c.errorStream
        val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
        c.disconnect()
        val json = try {
            JSONObject(text)
        } catch (e: Exception) {
            throw ApiException("Réponse inattendue du serveur ($code). Vérifie l’adresse.", code)
        }
        if (code !in 200..299 || json.has("error")) {
            throw ApiException(json.optString("error", "Erreur $code"), code)
        }
        return json
    }

    private fun call(method: String, path: String, body: JSONObject? = null, auth: Boolean = true, base: String = Prefs.serverUrl): JSONObject {
        val c = open(base, path, method, auth)
        if (body != null) {
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        }
        return readJson(c)
    }

    suspend fun ping(base: String): JSONObject = withContext(Dispatchers.IO) {
        val j = call("GET", "/ping", auth = false, base = base)
        if (j.optString("app") != "phototheque") throw ApiException("Ce serveur n’est pas une Photothèque.")
        j
    }

    suspend fun login(base: String, user: String, pass: String): String = withContext(Dispatchers.IO) {
        val body = JSONObject().put("username", user).put("password", pass).put("device", Build.MANUFACTURER + " " + Build.MODEL)
        call("POST", "/login", body, auth = false, base = base).getString("token")
    }

    suspend fun logout() = withContext(Dispatchers.IO) {
        try { call("POST", "/logout", JSONObject()) } catch (_: Exception) { }
    }

    suspend fun meta(): Meta = withContext(Dispatchers.IO) {
        val j = call("GET", "/meta")
        val folders = j.getJSONArray("folders").let { a -> (0 until a.length()).map { val o = a.getJSONObject(it); NamedItem(o.getInt("id"), o.getString("name")) } }
        val tags = j.getJSONArray("tags").let { a -> (0 until a.length()).map { val o = a.getJSONObject(it); NamedItem(o.getInt("id"), o.getString("name"), o.optString("color"), o.optString("kind", "person")) } }
        Meta(folders, tags)
    }

    /** Dossiers et tags avec leur nombre de photos et une couverture. */
    suspend fun albums(): List<Album> = withContext(Dispatchers.IO) {
        try {
            val j = call("GET", "/albums")
            fun list(key: String, isFolder: Boolean) = j.getJSONArray(key).let { a ->
                (0 until a.length()).map {
                    val o = a.getJSONObject(it)
                    Album(o.getInt("id"), o.getString("name"), isFolder, o.optString("kind", "person"), o.optString("color"),
                        o.optInt("n", 0), if (o.isNull("cover")) null else o.getInt("cover"))
                }
            }
            // Album spécial : les photos sans aucun tag
            val untagged = j.optJSONObject("untagged")?.let { u ->
                listOf(Album(0, "À taguer", false, "untagged", "#FF8A3D", u.optInt("n", 0), if (u.isNull("cover")) null else u.getInt("cover")))
            } ?: emptyList()
            untagged + list("tags", false) + list("folders", true)
        } catch (e: ApiException) {
            if (e.code != 404) throw e
            // Site pas encore mis à jour : liste simple, sans nombre ni couverture
            val m = meta()
            m.tags.map { Album(it.id, it.name, false, it.kind, it.color, -1, null) } +
                m.folders.map { Album(it.id, it.name, true, "folder", "", -1, null) }
        }
    }

    /** Actions groupées sur plusieurs photos du serveur. Retourne le nombre de photos traitées. */
    suspend fun bulk(ids: Collection<Int>, addTags: List<Int> = emptyList(), removeTags: List<Int> = emptyList(),
                     addFolders: List<Int> = emptyList(), removeFolders: List<Int> = emptyList(), trash: Boolean = false): Int = withContext(Dispatchers.IO) {
        val o = JSONObject()
            .put("ids", JSONArray(ids.toList()))
            .put("add_tags", JSONArray(addTags)).put("remove_tags", JSONArray(removeTags))
            .put("add_folders", JSONArray(addFolders)).put("remove_folders", JSONArray(removeFolders))
            .put("trash", trash)
        call("POST", "/media/bulk", o).optInt("count", ids.size)
    }

    suspend fun createFolder(name: String): Int = withContext(Dispatchers.IO) {
        call("POST", "/folder/create", JSONObject().put("name", name)).getInt("id")
    }

    suspend fun createTag(name: String): Int = withContext(Dispatchers.IO) {
        call("POST", "/tag/create", JSONObject().put("name", name)).getInt("id")
    }

    suspend fun monthCount(): Int = withContext(Dispatchers.IO) {
        call("GET", "/stats").optInt("month", 0)
    }

    /** Photos du serveur (une page), avec les filtres de la galerie. */
    suspend fun media(params: Map<String, String>, page: Int): JSONObject = withContext(Dispatchers.IO) {
        val qs = (params + ("page" to page.toString())).filterValues { it.isNotEmpty() }
            .map { java.net.URLEncoder.encode(it.key, "UTF-8") + "=" + java.net.URLEncoder.encode(it.value, "UTF-8") }
            .joinToString("&")
        call("GET", "/media?$qs")
    }

    suspend fun places(): List<NamedItem> = withContext(Dispatchers.IO) {
        val a = call("GET", "/places").getJSONArray("places")
        (0 until a.length()).map { val o = a.getJSONObject(it); NamedItem(o.getInt("id"), o.getString("name") + " (" + o.getInt("n") + ")") }
    }

    suspend fun timeline(): JSONObject = withContext(Dispatchers.IO) { call("GET", "/timeline") }

    suspend fun mediaInfo(id: Int): JSONObject = withContext(Dispatchers.IO) { call("GET", "/media/$id/info") }

    suspend fun mediaTag(id: Int, tagId: Int, add: Boolean) = withContext(Dispatchers.IO) {
        call("POST", "/media/$id/tag", JSONObject().put("tag_id", tagId).put("action", if (add) "add" else "remove"))
    }

    suspend fun mediaFolder(id: Int, folderId: Int, add: Boolean) = withContext(Dispatchers.IO) {
        call("POST", "/media/$id/folder", JSONObject().put("folder_id", folderId).put("action", if (add) "add" else "remove"))
    }

    suspend fun mediaTrash(id: Int) = withContext(Dispatchers.IO) { call("POST", "/media/$id/trash", JSONObject()) }

    fun originalUrl(id: Int): String = Prefs.serverUrl + "/api/media/$id/original"

    fun authHeaders(): Map<String, String> = mapOf("Authorization" to "Bearer " + Prefs.token)

    /** Aperçu grand format d'une photo (bloquant). */
    fun previewBytes(id: Int): ByteArray? {
        val c = open(Prefs.serverUrl, "/media/$id/preview", "GET", true)
        return try {
            if (c.responseCode == 200) c.inputStream.use { it.readBytes() } else null
        } finally {
            c.disconnect()
        }
    }

    /** Miniature d'une photo du serveur (bloquant). */
    fun thumbBytes(id: Int): ByteArray? {
        val c = open(Prefs.serverUrl, "/media/$id/thumb", "GET", true)
        return try {
            if (c.responseCode == 200) c.inputStream.use { it.readBytes() } else null
        } finally {
            c.disconnect()
        }
    }

    /** Adresse à usage unique qui ouvre la galerie web déjà connectée. */
    suspend fun webLoginUrl(next: String = "/"): String = withContext(Dispatchers.IO) {
        call("POST", "/webcode", JSONObject().put("next", next)).getString("url")
    }

    /** Envoi multipart (bloquant : à appeler depuis Dispatchers.IO). */
    fun multipart(path: String, fields: Map<String, String>, files: List<FilePart>): JSONObject {
        val boundary = "----Phototheque" + UUID.randomUUID().toString().replace("-", "")
        val buf = ByteArrayOutputStream()
        val out = DataOutputStream(buf)
        for ((k, v) in fields) {
            out.writeBytes("--$boundary\r\n")
            out.writeBytes("Content-Disposition: form-data; name=\"$k\"\r\n\r\n")
            out.write(v.toByteArray(Charsets.UTF_8))
            out.writeBytes("\r\n")
        }
        for (f in files) {
            out.writeBytes("--$boundary\r\n")
            out.writeBytes("Content-Disposition: form-data; name=\"${f.field}\"; filename=\"${f.filename}\"\r\n")
            out.writeBytes("Content-Type: ${f.mime}\r\n\r\n")
            out.write(f.bytes)
            out.writeBytes("\r\n")
        }
        out.writeBytes("--$boundary--\r\n")
        out.flush()
        val payload = buf.toByteArray()
        val c = open(Prefs.serverUrl, path, "POST", true)
        c.doOutput = true
        c.setFixedLengthStreamingMode(payload.size)
        c.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
        c.outputStream.use { it.write(payload) }
        return readJson(c)
    }
}
