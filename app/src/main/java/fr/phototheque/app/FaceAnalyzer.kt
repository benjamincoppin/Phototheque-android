package fr.phototheque.app

import android.annotation.SuppressLint
import android.net.Uri
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.util.concurrent.ConcurrentHashMap

/** Un visage trouvé sur une photo, avec la personne suggérée. */
data class Face(
    val json: JSONObject,          // données brutes renvoyées au serveur (position, empreinte, âge…)
    val sug: Int,                  // personne suggérée (0 = aucune)
    val sure: Boolean,             // suggestion sûre : cochée d'office
    var on: Boolean,               // validée par l'utilisateur
)

/** Résultat de l'analyse d'une photo. */
data class Analysis(val people: Boolean, val faces: List<Face>) {
    fun toJson(): String = JSONObject().put("ok", true).put("people", people)
        .put("faces", JSONArray().apply { faces.forEach { put(it.json) } }).toString()

    companion object {
        fun parse(s: String): Analysis? = try {
            val o = JSONObject(s)
            if (!o.optBoolean("ok")) null else {
                val arr = o.optJSONArray("faces") ?: JSONArray()
                val faces = (0 until arr.length()).map {
                    val f = arr.getJSONObject(it)
                    val sure = f.optBoolean("sure")
                    Face(f, f.optInt("sug", 0), sure, sure)
                }
                Analysis(o.optBoolean("people", faces.isNotEmpty()), faces)
            }
        } catch (_: Exception) { null }
    }
}

/**
 * Reconnaissance des visages pour le tri : on réutilise exactement celle du site (mêmes modèles,
 * mêmes visages connus, même prise en compte des dates de naissance), dans une page web invisible.
 * Les photos du téléphone sont fournies à la page par une adresse locale interceptée : rien n'est envoyé.
 */
class FaceAnalyzer(private val activity: AppCompatActivity, private val host: FrameLayout) {

    data class Ready(val ok: Boolean, val people: Int, val tags: List<NamedItem>, val error: String)

    private var web: WebView? = null
    private val readyDeferred = CompletableDeferred<Ready>()
    private val pending = ConcurrentHashMap<String, CompletableDeferred<String>>()
    private val images = ConcurrentHashMap<String, Uri>()
    private var seq = 0
    private var origin = ""

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun start(): Ready {
        val url = try { Api.webLoginUrl("/analyze") } catch (e: Exception) {
            return Ready(false, 0, emptyList(), e.message ?: "serveur injoignable").also { readyDeferred.complete(it) }
        }
        origin = Uri.parse(url).let { it.scheme + "://" + it.authority }
        val w = WebView(activity)
        web = w
        w.settings.javaScriptEnabled = true
        w.settings.domStorageEnabled = true
        w.addJavascriptInterface(Bridge(), "AndroidTri")
        w.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val path = request.url.path ?: return null
                if (!path.startsWith("/__pt_local/")) return null
                val key = path.removePrefix("/__pt_local/").removeSuffix(".jpg")
                val uri = images.remove(key) ?: return WebResourceResponse("text/plain", "utf-8", 404, "Introuvable", emptyMap(), ByteArrayInputStream(ByteArray(0)))
                // Image réduite (1280 px), décodée par Android : HEIC compris
                val bmp = MediaRepo.decodeScaled(activity, uri, 1280)
                android.util.Log.i("PhotoTri", "image $key : ${bmp?.width}x${bmp?.height} ($uri)")
                val bytes = MediaRepo.jpeg(bmp, 88)
                    ?: return WebResourceResponse("text/plain", "utf-8", 404, "Illisible", emptyMap(), ByteArrayInputStream(ByteArray(0)))
                return WebResourceResponse("image/jpeg", null, 200, "OK", mapOf("Cache-Control" to "no-store"), ByteArrayInputStream(bytes))
            }
        }
        // La vue doit être attachée à l'écran pour que le calcul (WebGL) tourne normalement ; elle reste invisible.
        host.addView(w, FrameLayout.LayoutParams(2, 2))
        w.alpha = 0f
        w.loadUrl(url)
        return withTimeoutOrNull(60_000) { readyDeferred.await() }
            ?: Ready(false, 0, emptyList(), "la reconnaissance n’a pas démarré à temps")
    }

    /** Analyse une photo ; null si impossible (le tri se fera à la main). */
    suspend fun analyze(uri: Uri, takenMs: Long): Analysis? {
        val w = web ?: return null
        val key = "k" + (++seq)
        val d = CompletableDeferred<String>()
        pending[key] = d
        images[key] = uri
        withContext(Dispatchers.Main) {
            w.evaluateJavascript("window.ptAnalyze && ptAnalyze('$key', '$origin/__pt_local/$key.jpg', $takenMs)", null)
        }
        val res = withTimeoutOrNull(45_000) { d.await() }
        pending.remove(key); images.remove(key)
        return res?.let { Analysis.parse(it) }
    }

    fun stop() {
        web?.let { (it.parent as? ViewGroup)?.removeView(it); it.destroy() }
        web = null
    }

    private inner class Bridge {
        @JavascriptInterface
        fun ready(json: String) {
            android.util.Log.i("PhotoTri", "prêt : " + json.take(300))
            val r = try {
                val o = JSONObject(json)
                val arr = o.optJSONArray("tags") ?: JSONArray()
                val tags = (0 until arr.length()).map { arr.getJSONObject(it) }
                    .map { NamedItem(it.getInt("id"), it.getString("name"), color = it.optString("color"), kind = it.optString("kind", "person")) }
                Ready(o.optBoolean("ok"), o.optInt("people"), tags, o.optString("error"))
            } catch (e: Exception) { Ready(false, 0, emptyList(), e.message ?: "réponse invalide") }
            readyDeferred.complete(r)
        }

        @JavascriptInterface
        fun result(key: String, json: String) {
            android.util.Log.i("PhotoTri", "résultat $key : " + json.replace(Regex("\"d\":\"[^\"]+\""), "\"d\":\"…\"").take(400))
            pending[key]?.complete(json)
        }
    }
}
