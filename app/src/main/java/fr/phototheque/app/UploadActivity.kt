package fr.phototheque.app

import android.app.Activity
import android.os.Bundle
import android.provider.MediaStore
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Envoi de la file d'attente vers le serveur, puis suppression éventuelle du téléphone. */
class UploadActivity : AppCompatActivity() {

    private lateinit var db: LocalDb
    private var job: Job? = null
    private var toDelete: List<Long> = emptyList()
    private var okCount = 0
    private var errCount = 0

    private val deleteLauncher = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            db.markDeleted(toDelete)
            findViewById<TextView>(R.id.detail).text = summary() + "\n${toDelete.size} élément(s) supprimé(s) du téléphone."
        } else {
            findViewById<TextView>(R.id.detail).text = summary() + "\nSuppression annulée : les photos restent sur le téléphone."
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_upload)
        db = LocalDb.get(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        findViewById<MaterialButton>(R.id.btnAction).setOnClickListener {
            if (job?.isActive == true) job?.cancel() else finish()
        }
        start()
    }

    private fun summary(): String = "$okCount élément(s) envoyé(s)" + if (errCount > 0) ", $errCount en échec." else "."

    private fun start() {
        val title = findViewById<TextView>(R.id.title)
        val detail = findViewById<TextView>(R.id.detail)
        val thumb = findViewById<ImageView>(R.id.thumb)
        val itemBar = findViewById<LinearProgressIndicator>(R.id.itemProgress)
        val totalBar = findViewById<LinearProgressIndicator>(R.id.totalProgress)
        val errors = findViewById<TextView>(R.id.errors)
        val action = findViewById<MaterialButton>(R.id.btnAction)

        if (Prefs.wifiOnly && !Uploader.isUnmetered(this)) {
            title.text = "En attente du Wi-Fi"
            detail.text = "L’envoi est réglé sur « Wi-Fi uniquement ». Connecte-toi au Wi-Fi puis reviens ici, ou change le réglage."
            action.text = "Fermer"
            return
        }
        if (!Uploader.isOnline(this)) {
            title.text = "Pas de connexion"
            detail.text = "Reviens quand le téléphone est connecté à Internet."
            action.text = "Fermer"
            return
        }

        job = lifecycleScope.launch {
            val queue = withContext(Dispatchers.IO) { db.pending() }
            if (queue.isEmpty()) {
                title.text = "Rien à envoyer"
                detail.text = "Tout est déjà sur ton serveur."
                action.text = "Fermer"
                offerDelete()
                return@launch
            }
            val errLines = ArrayList<String>()
            for ((i, item) in queue.withIndex()) {
                if (!isActive) break
                title.text = "Envoi ${i + 1} sur ${queue.size}"
                detail.text = item.name
                totalBar.setProgressCompat((i * 1000) / queue.size, true)
                itemBar.setProgressCompat(0, false)
                val bmp = withContext(Dispatchers.IO) { MediaRepo.thumbnail(this@UploadActivity, item.uri, 320) }
                thumb.setImageBitmap(bmp)
                try {
                    val serverId = Uploader.upload(this@UploadActivity, item) { p ->
                        runOnUiThread { itemBar.setProgressCompat((p * 1000).toInt(), true) }
                    }
                    withContext(Dispatchers.IO) { db.markDone(item.mediaId, serverId) }
                    okCount++
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    errCount++
                    val msg = e.message ?: e.javaClass.simpleName
                    withContext(Dispatchers.IO) { db.markError(item.mediaId, msg) }
                    errLines.add("• ${item.name} : $msg")
                    errors.text = errLines.takeLast(5).joinToString("\n")
                    errors.visibility = View.VISIBLE
                    if (e is ApiException && e.code == 401) break
                }
            }
            totalBar.setProgressCompat(1000, true)
            title.text = if (errCount == 0) "Envoi terminé" else "Envoi terminé avec des erreurs"
            detail.text = summary() + if (errCount > 0) "\nLes éléments en échec seront reproposés au prochain envoi." else ""
            action.text = "Fermer"
            offerDelete()
        }
        job?.invokeOnCompletion { cause ->
            if (cause != null) runOnUiThread {
                title.text = "Envoi interrompu"
                detail.text = summary() + "\nLe reste sera envoyé la prochaine fois."
                action.text = "Fermer"
            }
        }
    }

    private fun offerDelete() {
        if (!Prefs.deleteAfterUpload) return
        val list = db.uploadedNotDeleted()
        if (list.isEmpty()) return
        toDelete = list.map { it.first }
        try {
            val pi = MediaStore.createDeleteRequest(contentResolver, list.map { it.second })
            deleteLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
        } catch (e: Exception) {
            findViewById<TextView>(R.id.detail).text = summary() + "\nSuppression impossible : ${e.message}"
        }
    }
}
