package fr.phototheque.app

import android.Manifest
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.ImageButton
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private val askPerms = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refresh() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!Prefs.isLoggedIn) {
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
            return
        }
        setContentView(R.layout.activity_main)
        findViewById<ImageButton>(R.id.btnSettings).setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        findViewById<MaterialButton>(R.id.btnSort).setOnClickListener { startActivity(Intent(this, SortActivity::class.java)) }
        findViewById<MaterialButton>(R.id.btnPick).setOnClickListener { startActivity(Intent(this, PickActivity::class.java)) }
        findViewById<MaterialButton>(R.id.btnResume).setOnClickListener { startActivity(Intent(this, UploadActivity::class.java)) }
        findViewById<MaterialButton>(R.id.btnGallery).setOnClickListener { startActivity(Intent(this, GalleryActivity::class.java)) }
        findViewById<TextView>(R.id.permWarning).setOnClickListener { requestPerms() }
        findViewById<TextView>(R.id.server).text = Prefs.serverUrl
        if (!MediaRepo.hasMediaAccess(this)) requestPerms()
        Reminder.schedule(this)
        if (Prefs.autoUpdate && AppUpdater.shouldAutoCheck(this)) {
            val flow = UpdateFlow(this)
            flow.checkAndPropose(true) { info ->
                val b = findViewById<MaterialButton>(R.id.btnUpdate)
                if (info != null) {
                    b.text = "Mise à jour disponible (${info.label}) : installer"
                    b.visibility = View.VISIBLE
                    b.setOnClickListener { flow.start(info) }
                }
            }
        }
    }

    private fun requestPerms() {
        askPerms.launch(MediaRepo.mediaPermissions() + Manifest.permission.POST_NOTIFICATIONS)
    }

    override fun onResume() {
        super.onResume()
        if (Prefs.isLoggedIn) refresh()
    }

    private fun refresh() {
        val today = SimpleDateFormat("EEEE d MMMM", Locale.FRANCE).format(Date())
        findViewById<TextView>(R.id.today).text = today.replaceFirstChar { it.uppercase() }
        findViewById<TextView>(R.id.reminderLine).text =
            if (Prefs.reminderOn) String.format(Locale.FRANCE, "Rappel chaque soir à %02d:%02d", Prefs.reminderHour, Prefs.reminderMinute) else "Rappel désactivé"
        val warn = findViewById<TextView>(R.id.permWarning)
        when {
            !MediaRepo.hasMediaAccess(this) -> {
                warn.text = "L’appli n’a pas accès à tes photos. Touche ici pour l’autoriser."
                warn.visibility = View.VISIBLE
            }
            !MediaRepo.hasFullAccess(this) -> {
                warn.text = "Accès limité à certaines photos : choisis « Tout autoriser » pour que les nouvelles photos soient proposées. Touche ici."
                warn.visibility = View.VISIBLE
            }
            else -> warn.visibility = View.GONE
        }
        lifecycleScope.launch {
            val items = withContext(Dispatchers.IO) { MediaRepo.newItems(this@MainActivity) }
            val queue = withContext(Dispatchers.IO) { LocalDb.get(this@MainActivity).pendingCount() }
            val videos = items.count { it.isVideo }
            val photos = items.size - videos
            findViewById<TextView>(R.id.newCount).text = when (items.size) {
                0 -> "Rien de nouveau à trier"
                1 -> "1 nouvel élément à trier"
                else -> "${items.size} nouveaux éléments à trier"
            }
            findViewById<TextView>(R.id.newDetail).text =
                if (items.isEmpty()) "Tout est à jour." else "$photos photo${if (photos > 1) "s" else ""} · $videos vidéo${if (videos > 1) "s" else ""}"
            findViewById<MaterialButton>(R.id.btnSort).isEnabled = items.isNotEmpty()
            findViewById<TextView>(R.id.queueCount).text = queue.toString()
            val resume = findViewById<MaterialButton>(R.id.btnResume)
            resume.visibility = if (queue > 0) View.VISIBLE else View.GONE
            resume.text = "Envoyer les $queue élément(s) en attente"
            try {
                findViewById<TextView>(R.id.monthCount).text = Api.monthCount().toString()
            } catch (e: ApiException) {
                if (e.code == 401) {
                    Prefs.logout()
                    startActivity(Intent(this@MainActivity, LoginActivity::class.java))
                    finish()
                }
            } catch (_: Exception) {
                findViewById<TextView>(R.id.monthCount).text = "hors ligne"
            }
        }
    }
}
