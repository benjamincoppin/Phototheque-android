package fr.phototheque.app

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import kotlinx.coroutines.launch

/** Parcours de mise à jour partagé par l'accueil et les paramètres. */
class UpdateFlow(private val activity: AppCompatActivity) {

    /** Recherche une mise à jour ; [quiet] = ne rien afficher s'il n'y en a pas (vérification automatique). */
    fun checkAndPropose(quiet: Boolean, onResult: (UpdateInfo?) -> Unit = {}) {
        activity.lifecycleScope.launch {
            try {
                val info = AppUpdater.check()
                onResult(info)
                if (info != null) propose(info)
                else if (!quiet) Toast.makeText(activity, "L’appli est à jour (" + AppUpdater.currentLabel() + ").", Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                onResult(null)
                if (!quiet) Toast.makeText(activity, "Vérification impossible : " + (e.message ?: e.javaClass.simpleName), Toast.LENGTH_LONG).show()
            }
        }
    }

    fun propose(info: UpdateInfo) {
        val notes = info.notes.trim().takeIf { it.isNotEmpty() && it != "APK compilé automatiquement." }
        MaterialAlertDialogBuilder(activity)
            .setTitle("Mise à jour disponible")
            .setMessage("Nouvelle version : ${info.label}\nVersion actuelle : ${AppUpdater.currentLabel()}" + (if (notes != null) "\n\n$notes" else "") +
                "\n\nTes réglages et ton tri sont conservés.")
            .setNegativeButton("Plus tard", null)
            .setPositiveButton("Mettre à jour") { _, _ -> start(info) }
            .show()
    }

    fun start(info: UpdateInfo) {
        if (!AppUpdater.canInstall(activity)) {
            MaterialAlertDialogBuilder(activity)
                .setTitle("Une autorisation est nécessaire")
                .setMessage("Pour que Photothèque puisse se mettre à jour toute seule, active « Autoriser depuis cette source » sur l’écran suivant, puis reviens et touche à nouveau « Mettre à jour ». Cette autorisation n’est demandée qu’une fois.")
                .setNegativeButton("Annuler", null)
                .setPositiveButton("Ouvrir le réglage") { _, _ ->
                    activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + activity.packageName)))
                }
                .show()
            return
        }
        val bar = LinearProgressIndicator(activity).apply { max = 1000; isIndeterminate = false }
        val label = TextView(activity).apply { text = "Téléchargement…" }
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(60, 30, 60, 10)
            addView(label)
            addView(bar)
        }
        val dialog = MaterialAlertDialogBuilder(activity).setTitle("Mise à jour").setView(box).setCancelable(false).show()
        activity.lifecycleScope.launch {
            try {
                val apk = AppUpdater.download(activity, info) { p ->
                    activity.runOnUiThread {
                        bar.setProgressCompat((p * 1000).toInt(), true)
                        label.text = "Téléchargement… " + (p * 100).toInt() + " %"
                    }
                }
                label.text = "Installation…"
                AppUpdater.install(activity, apk)
                dialog.dismiss()
                Toast.makeText(activity, "Installation en cours : l’appli va redémarrer.", Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                dialog.dismiss()
                Toast.makeText(activity, "Mise à jour impossible : " + (e.message ?: e.javaClass.simpleName), Toast.LENGTH_LONG).show()
            }
        }
    }
}
