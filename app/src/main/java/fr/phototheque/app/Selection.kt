package fr.phototheque.app

import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch

/**
 * Barre d'actions groupées en bas de l'écran, pour les photos du serveur sélectionnées dans une grille :
 * ajouter ou retirer des tags (plusieurs d'un coup), mettre dans un dossier, corbeille.
 */
class SelectionBar(private val act: AppCompatActivity, private val adapter: LibraryAdapter, private val onChanged: () -> Unit) {

    private val bar: LinearLayout
    private val count: TextView
    private var meta: Meta? = null

    init {
        val dp = { v: Float -> AlbumUi.dp(act, v) }
        bar = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply { cornerRadius = dp(18f).toFloat(); setColor(ContextCompat.getColor(act, R.color.surface2)); setStroke(dp(1f), ContextCompat.getColor(act, R.color.line)) }
            setPadding(dp(14f), dp(8f), dp(14f), dp(10f))
            elevation = dp(8f).toFloat()
            visibility = View.GONE
            isClickable = true
        }
        val top = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        count = TextView(act).apply { setTextColor(ContextCompat.getColor(act, R.color.text)); textSize = 15f; typeface = Typeface.DEFAULT_BOLD }
        top.addView(count, LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(link("Tout") { adapter.selectAll() })
        top.addView(link("Annuler") { stop() })
        bar.addView(top)
        val row = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(button("+ Tags") { addTags() })
        row.addView(button("− Tag") { removeTags() })
        row.addView(button("📁 Dossier") { toFolder() })
        row.addView(button("Corbeille") { trash() })
        bar.addView(HorizontalScrollView(act).apply { isHorizontalScrollBarEnabled = false; addView(row) })
        val content = act.findViewById<FrameLayout>(android.R.id.content)
        content.addView(bar, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(dp(10f), 0, dp(10f), dp(14f)) })
        adapter.onSelection = { update() }
    }

    private fun link(t: String, click: () -> Unit) = TextView(act).apply {
        text = t; setTextColor(ContextCompat.getColor(act, R.color.blue)); textSize = 14f
        val p = AlbumUi.dp(act, 10f); setPadding(p, p, p, p)
        setOnClickListener { click() }
    }

    private fun button(t: String, click: () -> Unit) = MaterialButton(act, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
        text = t
        setOnClickListener { click() }
        layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginEnd = AlbumUi.dp(act, 6f) }
    }

    val active get() = adapter.selecting

    fun start() {
        adapter.selecting = true
        bar.visibility = View.VISIBLE
        update()
        Toast.makeText(act, "Touche les photos à sélectionner.", Toast.LENGTH_SHORT).show()
    }

    fun stop() {
        adapter.selecting = false
        bar.visibility = View.GONE
    }

    private fun update() {
        val n = adapter.selected.size
        count.text = if (n == 0) "Aucune photo" else if (n == 1) "1 photo" else "$n photos"
    }

    private fun ids(): List<Int>? {
        val ids = adapter.selected.toList()
        if (ids.isEmpty()) { Toast.makeText(act, "Sélectionne d’abord des photos.", Toast.LENGTH_SHORT).show(); return null }
        return ids
    }

    private fun withMeta(block: (Meta) -> Unit) {
        meta?.let { block(it); return }
        act.lifecycleScope.launch {
            try { val m = Api.meta(); meta = m; block(m) } catch (e: Exception) { Toast.makeText(act, "Serveur injoignable : ${e.message}", Toast.LENGTH_LONG).show() }
        }
    }

    private fun perform(msg: String, op: suspend (List<Int>) -> Int) {
        val ids = ids() ?: return
        act.lifecycleScope.launch {
            try {
                val n = op(ids)
                Toast.makeText(act, msg.replace("{n}", n.toString()), Toast.LENGTH_LONG).show()
                stop()
                onChanged()
            } catch (e: Exception) { Toast.makeText(act, "Échec : ${e.message}", Toast.LENGTH_LONG).show() }
        }
    }

    private fun addTags() {
        if (ids() == null) return
        withMeta { m ->
            val names = m.tags.map { it.name }.toTypedArray()
            val checked = BooleanArray(names.size)
            MaterialAlertDialogBuilder(act)
                .setTitle("Ajouter des tags à ${adapter.selected.size} photo(s)")
                .setMultiChoiceItems(names, checked) { _, i, on -> checked[i] = on }
                .setNeutralButton("Nouveau tag…") { _, _ -> askText("Nouveau tag", "Prénom, lieu, événement…") { n ->
                    act.lifecycleScope.launch {
                        try { val id = Api.createTag(n); meta = null; perform("« $n » ajouté à {n} photo(s).") { ids -> Api.bulk(ids, addTags = listOf(id)) } }
                        catch (e: Exception) { Toast.makeText(act, "Impossible de créer le tag : ${e.message}", Toast.LENGTH_LONG).show() }
                    }
                } }
                .setNegativeButton("Annuler", null)
                .setPositiveButton("Ajouter") { _, _ ->
                    val chosen = m.tags.filterIndexed { i, _ -> checked[i] }
                    if (chosen.isEmpty()) return@setPositiveButton
                    perform(chosen.joinToString(", ") { it.name } + " ajouté(s) à {n} photo(s).") { ids -> Api.bulk(ids, addTags = chosen.map { it.id }) }
                }
                .show()
        }
    }

    private fun removeTags() {
        if (ids() == null) return
        withMeta { m ->
            val names = m.tags.map { it.name }.toTypedArray()
            val checked = BooleanArray(names.size)
            MaterialAlertDialogBuilder(act)
                .setTitle("Retirer des tags")
                .setMultiChoiceItems(names, checked) { _, i, on -> checked[i] = on }
                .setNegativeButton("Annuler", null)
                .setPositiveButton("Retirer") { _, _ ->
                    val chosen = m.tags.filterIndexed { i, _ -> checked[i] }
                    if (chosen.isEmpty()) return@setPositiveButton
                    perform(chosen.joinToString(", ") { it.name } + " retiré(s) de {n} photo(s).") { ids -> Api.bulk(ids, removeTags = chosen.map { it.id }) }
                }
                .show()
        }
    }

    private fun toFolder() {
        if (ids() == null) return
        withMeta { m ->
            val names = (m.folders.map { "📁 " + it.name } + "+ Nouveau dossier…").toTypedArray()
            MaterialAlertDialogBuilder(act)
                .setTitle("Mettre dans le dossier")
                .setItems(names) { _, i ->
                    if (i < m.folders.size) {
                        val f = m.folders[i]
                        perform("{n} photo(s) ajoutée(s) à « ${f.name} ».") { ids -> Api.bulk(ids, addFolders = listOf(f.id)) }
                    } else askText("Nouveau dossier", "Ex. Vacances été 2027") { n ->
                        act.lifecycleScope.launch {
                            try { val id = Api.createFolder(n); meta = null; perform("{n} photo(s) ajoutée(s) à « $n ».") { ids -> Api.bulk(ids, addFolders = listOf(id)) } }
                            catch (e: Exception) { Toast.makeText(act, "Impossible de créer le dossier : ${e.message}", Toast.LENGTH_LONG).show() }
                        }
                    }
                }
                .setNegativeButton("Annuler", null)
                .show()
        }
    }

    private fun trash() {
        val ids = ids() ?: return
        MaterialAlertDialogBuilder(act)
            .setTitle("Mettre ${ids.size} photo(s) à la corbeille ?")
            .setMessage("Elles restent 30 jours dans la corbeille du site avant d’être supprimées.")
            .setNegativeButton("Annuler", null)
            .setPositiveButton("Corbeille") { _, _ -> perform("{n} photo(s) mise(s) à la corbeille.") { i -> Api.bulk(i, trash = true) } }
            .show()
    }

    private fun askText(title: String, hint: String, onOk: (String) -> Unit) {
        val input = EditText(act).apply { this.hint = hint; setSingleLine() }
        val wrap = FrameLayout(act).apply { val p = AlbumUi.dp(act, 20f); setPadding(p, AlbumUi.dp(act, 8f), p, 0); addView(input) }
        MaterialAlertDialogBuilder(act).setTitle(title).setView(wrap)
            .setNegativeButton("Annuler", null)
            .setPositiveButton("OK") { _, _ -> input.text.toString().trim().takeIf { it.isNotEmpty() }?.let(onOk) }
            .show()
    }
}
