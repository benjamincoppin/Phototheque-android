package fr.phototheque.app

import android.app.TimePickerDialog
import android.content.Intent
import android.os.Bundle
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class SettingsActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Ouvert depuis le site sans être connecté dans l'appli : passage par l'accueil (connexion)
        if (!Prefs.isLoggedIn) {
            startActivity(Intent(this, MainActivity::class.java))
            finish()
            return
        }
        setContentView(R.layout.activity_settings)
        findViewById<ImageButton>(R.id.btnBack).setOnClickListener {
            // Ouvert depuis le site : « retour » mène à l'accueil de l'appli
            if (isTaskRoot) startActivity(Intent(this, MainActivity::class.java))
            finish()
        }
        findViewById<TextView>(R.id.serverUrl).text = Prefs.serverUrl
        findViewById<TextView>(R.id.version).text = "Photothèque " + BuildConfig.VERSION_NAME

        val swReminder = findViewById<MaterialSwitch>(R.id.swReminder)
        swReminder.isChecked = Prefs.reminderOn
        swReminder.setOnCheckedChangeListener { _, on -> Prefs.reminderOn = on; Reminder.schedule(this) }

        val time = findViewById<TextView>(R.id.time)
        fun showTime() { time.text = String.format(Locale.FRANCE, "%02d:%02d", Prefs.reminderHour, Prefs.reminderMinute) }
        showTime()
        findViewById<android.view.View>(R.id.rowTime).setOnClickListener {
            TimePickerDialog(this, { _, h, m ->
                Prefs.reminderHour = h
                Prefs.reminderMinute = m
                showTime()
                Reminder.schedule(this)
            }, Prefs.reminderHour, Prefs.reminderMinute, true).show()
        }

        val swVideos = findViewById<MaterialSwitch>(R.id.swVideos)
        swVideos.isChecked = Prefs.includeVideos
        swVideos.setOnCheckedChangeListener { _, on -> Prefs.includeVideos = on }
        val swWifi = findViewById<MaterialSwitch>(R.id.swWifi)
        swWifi.isChecked = Prefs.wifiOnly
        swWifi.setOnCheckedChangeListener { _, on -> Prefs.wifiOnly = on }
        val swDelete = findViewById<MaterialSwitch>(R.id.swDelete)
        swDelete.isChecked = Prefs.deleteAfterUpload
        swDelete.setOnCheckedChangeListener { _, on -> Prefs.deleteAfterUpload = on }

        val baseline = findViewById<TextView>(R.id.baseline)
        fun showBaseline() {
            baseline.text = if (Prefs.baselineSec <= 0) "Toutes les photos du téléphone sont proposées au tri."
            else "Photos ajoutées depuis le " + SimpleDateFormat("d MMMM yyyy", Locale.FRANCE).format(Date(Prefs.baselineSec * 1000))
        }
        showBaseline()
        findViewById<MaterialButton>(R.id.btnHistory).setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle("Proposer toutes les anciennes photos ?")
                .setMessage("Toutes les photos du téléphone seront proposées au tri. Astuce : le bouton « Tout garder » permet d’envoyer d’un coup tout ce qui reste.")
                .setNegativeButton("Annuler", null)
                .setPositiveButton("Oui") { _, _ -> Prefs.baselineSec = 0; showBaseline() }
                .show()
        }
        findViewById<MaterialButton>(R.id.btnFromToday).setOnClickListener { Prefs.baselineSec = MediaRepo.startOfToday(); showBaseline() }
        // Export : la page du site, ouverte dans le navigateur (gère bien les gros téléchargements)
        findViewById<MaterialButton>(R.id.btnExport).setOnClickListener {
            lifecycleScope.launch {
                try {
                    val url = Api.webLoginUrl("/export")
                    startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)))
                } catch (e: Exception) {
                    android.widget.Toast.makeText(this@SettingsActivity, "Serveur injoignable : ${e.message}", android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }
        findViewById<MaterialButton>(R.id.btnRetryIgnored).setOnClickListener {
            LocalDb.get(this).forgetIgnored()
            Toast.makeText(this, "Les éléments ignorés seront reproposés au prochain tri.", Toast.LENGTH_SHORT).show()
        }

        val status = findViewById<TextView>(R.id.serverStatus)
        findViewById<MaterialButton>(R.id.btnTest).setOnClickListener {
            status.text = "Test en cours…"
            lifecycleScope.launch {
                status.text = try {
                    val p = Api.ping(Prefs.serverUrl)
                    Prefs.maxChunk = p.optInt("max_chunk", Prefs.maxChunk)
                    Api.monthCount()
                    "● Connecté (serveur " + p.optString("version") + ")"
                } catch (e: Exception) {
                    "Échec : " + (e.message ?: e.javaClass.simpleName)
                }
            }
        }

        // Mise à jour de l'appli
        findViewById<TextView>(R.id.appVersion).text = "Version installée : " + AppUpdater.currentLabel()
        val updStatus = findViewById<TextView>(R.id.updateStatus)
        updStatus.text = "Les nouvelles versions sont téléchargées depuis ton dépôt GitHub."
        val flow = UpdateFlow(this)
        findViewById<MaterialButton>(R.id.btnCheckUpdate).setOnClickListener {
            updStatus.text = "Recherche…"
            flow.checkAndPropose(false) { info ->
                updStatus.text = if (info != null) "Version disponible : ${info.label}" else "Aucune nouvelle version."
            }
        }
        val swAuto = findViewById<MaterialSwitch>(R.id.swAutoUpdate)
        swAuto.isChecked = Prefs.autoUpdate
        swAuto.setOnCheckedChangeListener { _, on -> Prefs.autoUpdate = on }

        findViewById<MaterialButton>(R.id.btnLogout).setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle("Se déconnecter ?")
                .setMessage("Les photos déjà envoyées restent sur ton serveur.")
                .setNegativeButton("Annuler", null)
                .setPositiveButton("Se déconnecter") { _, _ ->
                    lifecycleScope.launch {
                        Api.logout()
                        Prefs.logout()
                        Reminder.schedule(this@SettingsActivity)
                        startActivity(Intent(this@SettingsActivity, LoginActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
                    }
                }
                .show()
        }
    }
}
