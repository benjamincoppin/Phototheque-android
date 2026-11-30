package fr.phototheque.app

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch

/** Menu de l'appui long sur une photo : tags, détails, dossiers, corbeille. */
class MediaActions(private val activity: AppCompatActivity) {

    private fun dp(v: Float): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, activity.resources.displayMetrics).toInt()
    private fun color(c: String, def: String): Int = try { Color.parseColor(if (c.isNotEmpty()) c else def) } catch (e: Exception) { Color.parseColor(def) }
    private fun toast(msg: String) = Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()

    /** [onDone] reçoit true si l'élément a été retiré de la photothèque (corbeille). */
    fun show(item: LibItem, onDone: (Boolean) -> Unit = {}) {
        val sheet = BottomSheetDialog(activity)
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8f), dp(12f), dp(8f), dp(24f))
        }
        box.addView(TextView(activity).apply {
            text = (if (item.kind == "video") "Vidéo du " else "Photo du ") + frDate(item.takenAt)
            textSize = 16f
            setTextColor(Color.parseColor("#A3A8B3"))
            setPadding(dp(16f), dp(4f), dp(16f), dp(10f))
        })
        fun row(label: String, danger: Boolean = false, action: () -> Unit) {
            box.addView(TextView(activity).apply {
                text = label
                textSize = 18f
                setTextColor(if (danger) Color.parseColor("#FF8A3D") else Color.parseColor("#F2F3F5"))
                minHeight = dp(56f)
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16f), 0, dp(16f), 0)
                val ta = activity.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground))
                background = ta.getDrawable(0)
                ta.recycle()
                setOnClickListener { sheet.dismiss(); action() }
            })
        }
        row("🏷  Personnes et tags") { tags(item) }
        row("ℹ  Détails") { details(item) }
        row("📁  Ranger dans un dossier") { folders(item) }
        row("🗑  Mettre à la corbeille", danger = true) { trash(item, onDone) }
        sheet.setContentView(box)
        sheet.show()
    }

    private fun frDate(s: String): String = try {
        val d = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).parse(s)
        java.text.SimpleDateFormat("d MMMM yyyy 'à' HH:mm", java.util.Locale.FRANCE).format(d!!)
    } catch (e: Exception) { s }

    /** Tags : chaque toucher ajoute (✓) ou retire le tag, la liste reste ouverte. */
    private fun tags(item: LibItem) {
        activity.lifecycleScope.launch {
            val (info, meta) = try {
                Pair(Api.mediaInfo(item.id), Api.meta())
            } catch (e: Exception) { toast("Serveur injoignable : " + (e.message ?: "")); return@launch }
            val current = HashSet<Int>()
            val arr = info.getJSONArray("tags")
            for (i in 0 until arr.length()) current.add(arr.getJSONObject(i).getInt("id"))

            val sheet = BottomSheetDialog(activity)
            val box = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20f), dp(16f), dp(20f), dp(28f)) }
            box.addView(TextView(activity).apply {
                text = "Qui est sur la photo ?"
                textSize = 20f
                setTextColor(Color.parseColor("#F2F3F5"))
            })
            box.addView(TextView(activity).apply {
                text = "Touche pour ajouter ou retirer. Plusieurs tags possibles."
                setTextColor(Color.parseColor("#A3A8B3"))
                setPadding(0, dp(4f), 0, dp(12f))
            })
            val group = ChipGroup(activity).apply { chipSpacingHorizontal = dp(10f); chipSpacingVertical = dp(10f) }
            fun style(chip: Chip, t: NamedItem, on: Boolean) {
                chip.text = if (on) t.name + "  ✓" else t.name
                chip.chipBackgroundColor = ColorStateList.valueOf(if (on) color(t.color, "#C2560F") else Color.parseColor("#22252C"))
            }
            val sorted = meta.tags.sortedWith(compareBy<NamedItem>({ if (it.kind == "person") 0 else 1 }, { it.name.lowercase() }))
            for (t in sorted) {
                val chip = Chip(activity).apply {
                    textSize = 17f
                    chipMinHeight = dp(52f).toFloat()
                    setTextColor(Color.WHITE)
                    chipStrokeWidth = dp(2f).toFloat()
                    chipStrokeColor = ColorStateList.valueOf(color(t.color, "#4A4F59"))
                }
                style(chip, t, t.id in current)
                chip.setOnClickListener {
                    val add = t.id !in current
                    chip.isEnabled = false
                    activity.lifecycleScope.launch {
                        try {
                            Api.mediaTag(item.id, t.id, add)
                            if (add) current.add(t.id) else current.remove(t.id)
                            style(chip, t, add)
                            LibraryState.changed = true
                        } catch (e: Exception) { toast("Échec : " + (e.message ?: "")) }
                        chip.isEnabled = true
                    }
                }
                group.addView(chip)
            }
            group.addView(Chip(activity).apply {
                text = "+ Nouveau tag"
                textSize = 17f
                chipMinHeight = dp(52f).toFloat()
                setTextColor(Color.WHITE)
                chipBackgroundColor = ColorStateList.valueOf(Color.TRANSPARENT)
                chipStrokeWidth = dp(2f).toFloat()
                chipStrokeColor = ColorStateList.valueOf(Color.parseColor("#4A4F59"))
                setOnClickListener {
                    askText("Nouveau tag", "Prénom, lieu, événement…") { name ->
                        activity.lifecycleScope.launch {
                            try {
                                val id = Api.createTag(name)
                                Api.mediaTag(item.id, id, true)
                                LibraryState.changed = true
                                toast("« $name » créé et ajouté.")
                                sheet.dismiss()
                            } catch (e: Exception) { toast("Échec : " + (e.message ?: "")) }
                        }
                    }
                }
            })
            box.addView(group)
            sheet.setContentView(box)
            sheet.show()
        }
    }

    private fun details(item: LibItem) {
        activity.lifecycleScope.launch {
            try {
                val i = Api.mediaInfo(item.id)
                val tags = i.getJSONArray("tags").let { a -> (0 until a.length()).joinToString(", ") { a.getJSONObject(it).getString("name") } }
                val folders = i.getJSONArray("folders").let { a -> (0 until a.length()).joinToString(", ") { a.getJSONObject(it).getString("name") } }
                val lines = ArrayList<String>()
                lines.add("Prise le : " + i.optString("taken_label"))
                lines.add("Ajoutée le : " + i.optString("uploaded_label"))
                lines.add("Type : " + if (i.optString("kind") == "video") "vidéo" else "photo")
                if (!i.isNull("duration")) { val s = i.getLong("duration") / 1000; lines.add("Durée : ${s / 60}:${String.format("%02d", s % 60)}") }
                if (!i.isNull("width")) lines.add("Format : ${i.getInt("width")} × ${i.getInt("height")}")
                lines.add("Lieu : " + (if (i.isNull("place")) (if (i.isNull("lat")) "pas de position" else "nom en cours de recherche") else i.optString("place")))
                lines.add("Taille : " + i.optString("size_label"))
                lines.add("Fichier : " + i.optString("name"))
                lines.add("Tags : " + tags.ifEmpty { "aucun" })
                lines.add("Dossiers : " + folders.ifEmpty { "aucun (rangement par date)" })
                MaterialAlertDialogBuilder(activity).setTitle("Détails").setMessage(lines.joinToString("\n")).setPositiveButton("OK", null).show()
            } catch (e: Exception) { toast("Serveur injoignable : " + (e.message ?: "")) }
        }
    }

    private fun folders(item: LibItem) {
        activity.lifecycleScope.launch {
            val (info, meta) = try {
                Pair(Api.mediaInfo(item.id), Api.meta())
            } catch (e: Exception) { toast("Serveur injoignable : " + (e.message ?: "")); return@launch }
            val inFolders = HashSet<Int>()
            val arr = info.getJSONArray("folders")
            for (i in 0 until arr.length()) inFolders.add(arr.getJSONObject(i).getInt("id"))
            val names = meta.folders.map { it.name }.toTypedArray()
            val checked = meta.folders.map { it.id in inFolders }.toBooleanArray()
            MaterialAlertDialogBuilder(activity).setTitle("Dossiers")
                .setMultiChoiceItems(names, checked) { _, w, on -> checked[w] = on }
                .setNeutralButton("Nouveau dossier") { _, _ ->
                    askText("Nouveau dossier", "Ex. Vacances été 2027") { name ->
                        activity.lifecycleScope.launch {
                            try {
                                val id = Api.createFolder(name)
                                Api.mediaFolder(item.id, id, true)
                                LibraryState.changed = true
                                toast("Rangée dans « $name ».")
                            } catch (e: Exception) { toast("Échec : " + (e.message ?: "")) }
                        }
                    }
                }
                .setNegativeButton("Annuler", null)
                .setPositiveButton("Enregistrer") { _, _ ->
                    activity.lifecycleScope.launch {
                        try {
                            meta.folders.forEachIndexed { idx, f ->
                                val was = f.id in inFolders
                                if (checked[idx] != was) Api.mediaFolder(item.id, f.id, checked[idx])
                            }
                            LibraryState.changed = true
                            toast("Dossiers enregistrés.")
                        } catch (e: Exception) { toast("Échec : " + (e.message ?: "")) }
                    }
                }
                .show()
        }
    }

    private fun trash(item: LibItem, onDone: (Boolean) -> Unit) {
        MaterialAlertDialogBuilder(activity)
            .setTitle("Mettre à la corbeille ?")
            .setMessage("L’élément reste 30 jours dans la corbeille du site avant d’être supprimé définitivement.")
            .setNegativeButton("Annuler", null)
            .setPositiveButton("Corbeille") { _, _ ->
                activity.lifecycleScope.launch {
                    try {
                        Api.mediaTrash(item.id)
                        LibraryState.changed = true
                        toast("Mis à la corbeille.")
                        onDone(true)
                    } catch (e: Exception) { toast("Échec : " + (e.message ?: "")) }
                }
            }
            .show()
    }

    private fun askText(title: String, hint: String, onOk: (String) -> Unit) {
        val input = EditText(activity).apply { this.hint = hint; setSingleLine() }
        val box = FrameLayout(activity).apply { setPadding(dp(24f), dp(8f), dp(24f), 0); addView(input) }
        MaterialAlertDialogBuilder(activity)
            .setTitle(title)
            .setView(box)
            .setNegativeButton("Annuler", null)
            .setPositiveButton("Créer") { _, _ -> input.text.toString().trim().takeIf { it.isNotEmpty() }?.let(onOk) }
            .show()
    }

    @Suppress("unused")
    private fun dot(c: String) = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color(c, "#C2560F")) }
}
