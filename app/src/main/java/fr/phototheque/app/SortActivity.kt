package fr.phototheque.app

import android.annotation.SuppressLint
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/**
 * Deux modes :
 *  - tri du soir : un élément à la fois, glisser à droite pour garder, à gauche pour ignorer ;
 *  - sélection (extra "ids") : les photos choisies s'ouvrent en grand l'une après l'autre pour être taguées, puis tout est envoyé.
 * Dans les deux cas, toucher la photo ouvre la liste des tags ; chaque toucher ajoute un tag.
 */
class SortActivity : AppCompatActivity() {

    private var items: List<MediaItem> = emptyList()
    private var index = 0
    private var kept = 0
    private var selectionMode = false
    private val history = ArrayList<Pair<Int, Boolean>>() // (index, gardé ?)
    private var meta = Meta(emptyList(), emptyList())
    private var folderId = 0
    private var folderName = ""
    private var loadJob: Job? = null
    private lateinit var db: LocalDb

    /** Tags choisis pour chaque élément, et étiquettes posées à l'endroit touché. */
    private val tagsFor = HashMap<Long, LinkedHashSet<Int>>()
    private val labelsFor = HashMap<Long, MutableList<Triple<Int, Float, Float>>>()

    private lateinit var card: FrameLayout
    private lateinit var photo: ImageView
    private lateinit var labels: FrameLayout
    private lateinit var tagGroup: ChipGroup
    private lateinit var stampKeep: TextView
    private lateinit var stampSkip: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_sort)
        db = LocalDb.get(this)
        card = findViewById(R.id.card)
        photo = findViewById(R.id.photo)
        labels = findViewById(R.id.labels)
        tagGroup = findViewById(R.id.tags)
        stampKeep = findViewById(R.id.stampKeep)
        stampSkip = findViewById(R.id.stampSkip)
        folderId = Prefs.stickyFolderId
        folderName = Prefs.stickyFolderName
        val ids = intent.getLongArrayExtra(EXTRA_IDS)
        selectionMode = ids != null

        findViewById<ImageButton>(R.id.btnBack).setOnClickListener { leave() }
        findViewById<ImageButton>(R.id.btnKeep).setOnClickListener { decide(true) }
        findViewById<ImageButton>(R.id.btnSkip).setOnClickListener { decide(false) }
        findViewById<ImageButton>(R.id.btnUndo).setOnClickListener { undo() }
        findViewById<MaterialButton>(R.id.btnFolder).setOnClickListener { chooseFolder() }
        findViewById<MaterialButton>(R.id.btnAddTag).setOnClickListener { openTagSheet(null) }
        findViewById<MaterialButton>(R.id.btnPrev).setOnClickListener { go(-1) }
        findViewById<MaterialButton>(R.id.btnNext).setOnClickListener { go(+1) }
        val topAction = findViewById<TextView>(R.id.btnKeepAll)
        topAction.text = if (selectionMode) "Tout envoyer" else "Tout garder"
        topAction.setOnClickListener { if (selectionMode) showDone() else keepAll() }
        findViewById<MaterialButton>(R.id.btnUpload).setOnClickListener { sendAndUpload() }
        findViewById<MaterialButton>(R.id.btnDoneUndo).setOnClickListener {
            if (selectionMode) { index = maxOf(0, items.size - 1); show() } else undo()
        }
        findViewById<MaterialButton>(R.id.btnDoneHome).setOnClickListener { leave() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { leave() }
        })
        findViewById<View>(R.id.decideRow).visibility = if (selectionMode) View.GONE else View.VISIBLE
        findViewById<View>(R.id.navRow).visibility = if (selectionMode) View.VISIBLE else View.GONE
        setupTouch()
        updateFolderButton()

        lifecycleScope.launch {
            items = withContext(Dispatchers.IO) {
                if (ids != null) MediaRepo.byIds(this@SortActivity, ids) else MediaRepo.newItems(this@SortActivity)
            }
            try {
                meta = Api.meta()
                if (folderId != 0 && meta.folders.none { it.id == folderId }) { folderId = 0; folderName = "" }
                updateFolderButton()
            } catch (e: Exception) {
                Toast.makeText(this@SortActivity, "Serveur injoignable : les tags seront indisponibles.", Toast.LENGTH_LONG).show()
            }
            show()
        }
    }

    private fun leave() {
        if (selectionMode && index < items.size && items.isNotEmpty()) {
            MaterialAlertDialogBuilder(this)
                .setTitle("Quitter sans envoyer ?")
                .setMessage("Les photos choisies et leurs tags ne seront pas envoyés.")
                .setNegativeButton("Rester", null)
                .setPositiveButton("Quitter") { _, _ -> finish() }
                .show()
        } else finish()
    }

    // ---------- Affichage ----------

    private fun show() {
        if (index >= items.size) { showDone(); return }
        findViewById<View>(R.id.sortPane).visibility = View.VISIBLE
        findViewById<View>(R.id.donePane).visibility = View.GONE
        val m = items[index]
        findViewById<TextView>(R.id.position).text =
            if (selectionMode) "Photo ${index + 1} sur ${items.size}" else "${index + 1} sur ${items.size} · $kept gardé(s)"
        findViewById<LinearProgressIndicator>(R.id.progress).setProgressCompat(((index + 1) * 100) / maxOf(1, items.size), true)
        findViewById<TextView>(R.id.kind).text = when {
            m.isVideo -> "VIDÉO · " + duration(m.durationMs)
            m.name.startsWith("Screenshot", true) || m.name.contains("capture", true) -> "CAPTURE"
            else -> "PHOTO"
        }
        findViewById<TextView>(R.id.size).text = sizeLabel(m.size)
        findViewById<ImageView>(R.id.playIcon).visibility = if (m.isVideo) View.VISIBLE else View.GONE
        val date = SimpleDateFormat("EEEE d MMM yyyy · HH:mm", Locale.FRANCE).format(Date(m.takenMs))
        findViewById<TextView>(R.id.date).text = date.replaceFirstChar { it.uppercase() }
        val next = findViewById<MaterialButton>(R.id.btnNext)
        next.text = if (index == items.size - 1) "Terminer ✓" else "Suivante ›"
        findViewById<MaterialButton>(R.id.btnPrev).isEnabled = index > 0
        resetCard()
        renderTags()
        photo.setImageDrawable(null)
        loadJob?.cancel()
        loadJob = lifecycleScope.launch {
            val bmp = withContext(Dispatchers.IO) { MediaRepo.thumbnail(this@SortActivity, m.uri, 1440) }
            photo.setImageBitmap(bmp)
        }
    }

    private fun showDone() {
        findViewById<View>(R.id.sortPane).visibility = View.GONE
        findViewById<View>(R.id.donePane).visibility = View.VISIBLE
        val up = findViewById<MaterialButton>(R.id.btnUpload)
        val back = findViewById<MaterialButton>(R.id.btnDoneUndo)
        if (selectionMode) {
            val tagged = items.count { (tagsFor[it.id]?.size ?: 0) > 0 }
            findViewById<TextView>(R.id.doneTitle).text = "${items.size} élément(s) prêt(s)"
            findViewById<TextView>(R.id.doneText).text = "$tagged tagué(s)" + if (folderId != 0) " · dossier « $folderName »" else ""
            up.visibility = if (items.isNotEmpty()) View.VISIBLE else View.GONE
            up.text = "Envoyer les ${items.size} élément(s)"
            back.text = "Revenir aux photos"
            back.visibility = if (items.isNotEmpty()) View.VISIBLE else View.GONE
        } else {
            val pending = db.pendingCount()
            findViewById<TextView>(R.id.doneTitle).text = if (items.isEmpty()) "Rien à trier" else "Tri terminé"
            findViewById<TextView>(R.id.doneText).text =
                if (items.isEmpty()) "Aucune nouvelle photo depuis le dernier tri." else "$kept élément(s) gardé(s) sur ${items.size}."
            up.visibility = if (pending > 0) View.VISIBLE else View.GONE
            up.text = "Envoyer maintenant ($pending)"
            back.text = "Revenir au dernier élément"
            back.visibility = if (history.isNotEmpty()) View.VISIBLE else View.GONE
        }
    }

    private fun tagById(id: Int): NamedItem? = meta.tags.firstOrNull { it.id == id }

    private fun parse(c: String, def: String): Int = try { Color.parseColor(if (c.isNotEmpty()) c else def) } catch (e: Exception) { Color.parseColor(def) }

    private fun dp(v: Float): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics).toInt()

    /** Puces des tags de l'élément affiché (touchées : retrait) et étiquettes sur la photo. */
    private fun renderTags() {
        tagGroup.removeAllViews()
        labels.removeAllViews()
        if (index >= items.size) return
        val id = items[index].id
        for (tid in tagsFor[id] ?: emptySet<Int>()) {
            val t = tagById(tid) ?: continue
            val chip = Chip(this).apply {
                text = t.name
                isCloseIconVisible = true
                setTextColor(Color.WHITE)
                chipBackgroundColor = ColorStateList.valueOf(parse(t.color, "#C2560F"))
                closeIconTint = ColorStateList.valueOf(Color.WHITE)
                setOnCloseIconClickListener { removeTag(id, tid) }
            }
            tagGroup.addView(chip)
        }
        findViewById<TextView>(R.id.tagHint).visibility = if ((tagsFor[id]?.size ?: 0) == 0) View.VISIBLE else View.GONE
        labels.post {
            val w = labels.width.toFloat()
            val h = labels.height.toFloat()
            if (w <= 0f || index >= items.size || items[index].id != id) return@post
            for ((tid, fx, fy) in labelsFor[id] ?: emptyList()) {
                val t = tagById(tid) ?: continue
                val tv = TextView(this).apply {
                    text = t.name
                    setTextColor(Color.WHITE)
                    textSize = 14f
                    setPadding(dp(10f), dp(4f), dp(10f), dp(4f))
                    background = GradientDrawable().apply { cornerRadius = dp(14f).toFloat(); setColor(parse(t.color, "#C2560F")) }
                    elevation = dp(3f).toFloat()
                }
                tv.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
                val lp = FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT)
                lp.gravity = Gravity.TOP or Gravity.START
                lp.leftMargin = (fx * w - tv.measuredWidth / 2f).toInt().coerceIn(0, maxOf(0, (w - tv.measuredWidth).toInt()))
                lp.topMargin = (fy * h - tv.measuredHeight / 2f).toInt().coerceIn(0, maxOf(0, (h - tv.measuredHeight).toInt()))
                labels.addView(tv, lp)
            }
        }
    }

    private fun addTag(tid: Int, pos: Pair<Float, Float>?) {
        if (index >= items.size) return
        val id = items[index].id
        tagsFor.getOrPut(id) { LinkedHashSet() }.add(tid)
        if (pos != null) labelsFor.getOrPut(id) { ArrayList() }.add(Triple(tid, pos.first, pos.second))
        renderTags()
    }

    private fun removeTag(mediaId: Long, tid: Int) {
        tagsFor[mediaId]?.remove(tid)
        labelsFor[mediaId]?.removeAll { it.first == tid }
        renderTags()
    }

    /** Liste des tags en gros boutons : un toucher = un tag ajouté. */
    private fun openTagSheet(pos: Pair<Float, Float>?) {
        if (index >= items.size) return
        val sheet = BottomSheetDialog(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), dp(16f), dp(20f), dp(28f))
        }
        box.addView(TextView(this).apply {
            text = "Qui est sur la photo ?"
            textSize = 20f
            setTextColor(Color.parseColor("#F2F3F5"))
            setPadding(0, 0, 0, dp(12f))
        })
        val group = ChipGroup(this).apply { chipSpacingHorizontal = dp(10f); chipSpacingVertical = dp(10f) }
        val current = tagsFor[items[index].id] ?: emptySet<Int>()
        val sorted = meta.tags.sortedWith(compareBy<NamedItem>({ if (it.kind == "person") 0 else 1 }, { it.name.lowercase() }))
        for (t in sorted) {
            group.addView(Chip(this).apply {
                text = if (t.id in current) t.name + " ✓" else t.name
                textSize = 17f
                chipMinHeight = dp(52f).toFloat()
                setTextColor(Color.parseColor("#F2F3F5"))
                chipBackgroundColor = ColorStateList.valueOf(Color.parseColor("#22252C"))
                chipStrokeWidth = dp(2f).toFloat()
                chipStrokeColor = ColorStateList.valueOf(parse(t.color, "#4A4F59"))
                chipIcon = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(parse(t.color, "#C2560F")); setSize(dp(14f), dp(14f)) }
                isChipIconVisible = true
                setOnClickListener { sheet.dismiss(); addTag(t.id, pos) }
            })
        }
        group.addView(Chip(this).apply {
            text = "+ Nouveau tag"
            textSize = 17f
            chipMinHeight = dp(52f).toFloat()
            setTextColor(Color.parseColor("#F2F3F5"))
            chipBackgroundColor = ColorStateList.valueOf(Color.TRANSPARENT)
            chipStrokeWidth = dp(2f).toFloat()
            chipStrokeColor = ColorStateList.valueOf(Color.parseColor("#4A4F59"))
            setOnClickListener { sheet.dismiss(); newTag(pos) }
        })
        if (meta.tags.isEmpty()) {
            box.addView(TextView(this).apply {
                text = "Aucun tag pour l’instant : crée le premier (par exemple un prénom)."
                setTextColor(Color.parseColor("#A3A8B3"))
                setPadding(0, 0, 0, dp(10f))
            })
        }
        box.addView(group)
        sheet.setContentView(box)
        sheet.show()
    }

    private fun updateFolderButton() {
        findViewById<MaterialButton>(R.id.btnFolder).text =
            if (folderId == 0) "Dossier : automatique (par date)" else "Dossier : $folderName (+ par date)"
    }

    // ---------- Navigation et décisions ----------

    private fun go(delta: Int) {
        val target = index + delta
        if (target < 0) return
        if (target >= items.size) { index = items.size; showDone(); return }
        index = target
        show()
    }

    private fun tagsOf(m: MediaItem): List<Int> = tagsFor[m.id]?.toList() ?: emptyList()

    private fun folders(): List<Int> = if (folderId != 0) listOf(folderId) else emptyList()

    private fun decide(keep: Boolean) {
        if (index >= items.size) return
        val m = items[index]
        if (keep) {
            db.keep(m, tagsOf(m), folders())
            kept++
        } else {
            db.ignore(m.id)
        }
        history.add(index to keep)
        index++
        show()
    }

    private fun undo() {
        if (history.isEmpty()) return
        val (i, wasKept) = history.removeAt(history.size - 1)
        db.undo(items[i].id)
        if (wasKept) kept--
        index = i
        show()
    }

    private fun keepAll() {
        val left = items.size - index
        if (left <= 0) return
        MaterialAlertDialogBuilder(this)
            .setTitle("Tout garder ?")
            .setMessage("Les $left élément(s) restant(s) seront envoyés" + (if (folderId != 0) " dans le dossier « $folderName »" else "") + ".")
            .setNegativeButton("Annuler", null)
            .setPositiveButton("Tout garder") { _, _ ->
                while (index < items.size) {
                    db.keep(items[index], tagsOf(items[index]), folders())
                    history.add(index to true)
                    kept++
                    index++
                }
                show()
            }
            .show()
    }

    private fun sendAndUpload() {
        if (selectionMode) {
            for (m in items) db.keep(m, tagsOf(m), folders())
        }
        startActivity(Intent(this, UploadActivity::class.java))
        finish()
    }

    private fun chooseFolder() {
        val names = arrayOf("Automatique (par date)") + meta.folders.map { it.name }.toTypedArray() + arrayOf("+ Nouveau dossier…")
        MaterialAlertDialogBuilder(this)
            .setTitle("Ranger aussi dans un dossier")
            .setItems(names) { _, which ->
                when {
                    which == 0 -> setFolder(0, "")
                    which == names.size - 1 -> newFolder()
                    else -> meta.folders[which - 1].let { setFolder(it.id, it.name) }
                }
            }
            .show()
    }

    private fun setFolder(id: Int, name: String) {
        folderId = id
        folderName = name
        Prefs.stickyFolderId = id
        Prefs.stickyFolderName = name
        updateFolderButton()
    }

    private fun askText(title: String, hint: String, onOk: (String) -> Unit) {
        val input = EditText(this).apply { this.hint = hint; setSingleLine() }
        val box = FrameLayout(this).apply { setPadding(dp(24f), dp(8f), dp(24f), 0); addView(input) }
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setView(box)
            .setNegativeButton("Annuler", null)
            .setPositiveButton("Créer") { _, _ -> input.text.toString().trim().takeIf { it.isNotEmpty() }?.let(onOk) }
            .show()
    }

    private fun newFolder() = askText("Nouveau dossier", "Ex. Vacances été 2027") { name ->
        lifecycleScope.launch {
            try {
                val id = Api.createFolder(name)
                meta = Meta(meta.folders + NamedItem(id, name), meta.tags)
                setFolder(id, name)
            } catch (e: Exception) {
                Toast.makeText(this@SortActivity, "Impossible de créer le dossier : ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun newTag(pos: Pair<Float, Float>?) = askText("Nouveau tag", "Prénom, lieu, événement…") { name ->
        lifecycleScope.launch {
            try {
                val id = Api.createTag(name)
                meta = Meta(meta.folders, meta.tags + NamedItem(id, name, "#C2560F", "person"))
                addTag(id, pos)
            } catch (e: Exception) {
                Toast.makeText(this@SortActivity, "Impossible de créer le tag : ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    // ---------- Toucher et glisser ----------

    @SuppressLint("ClickableViewAccessibility")
    private fun setupTouch() {
        var downX = 0f
        var downY = 0f
        var localX = 0f
        var localY = 0f
        card.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX; downY = ev.rawY; localX = ev.x; localY = ev.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downX
                    v.translationX = dx
                    v.translationY = (ev.rawY - downY) * 0.2f
                    v.rotation = dx / v.width * 12f
                    if (!selectionMode) {
                        val ratio = (abs(dx) / (v.width * 0.3f)).coerceIn(0f, 1f)
                        stampKeep.alpha = if (dx > 0) ratio else 0f
                        stampSkip.alpha = if (dx < 0) ratio else 0f
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val dx = ev.rawX - downX
                    val dy = ev.rawY - downY
                    if (abs(dx) > v.width * 0.3f && ev.actionMasked == MotionEvent.ACTION_UP) {
                        val right = dx > 0
                        v.animate().translationX(if (right) v.width * 1.5f else -v.width * 1.5f).rotation(if (right) 20f else -20f)
                            .setDuration(180).withEndAction {
                                if (selectionMode) go(if (right) -1 else +1) else decide(right)
                                resetCard()
                            }.start()
                    } else {
                        v.animate().translationX(0f).translationY(0f).rotation(0f).setDuration(150).start()
                        stampKeep.alpha = 0f
                        stampSkip.alpha = 0f
                        if (ev.actionMasked == MotionEvent.ACTION_UP && abs(dx) < dp(12f) && abs(dy) < dp(12f)) {
                            v.performClick()
                            val fx = (localX / maxOf(1, v.width)).coerceIn(0f, 1f)
                            val fy = (localY / maxOf(1, v.height)).coerceIn(0f, 1f)
                            openTagSheet(fx to fy)
                        }
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun resetCard() {
        card.animate().cancel()
        card.translationX = 0f
        card.translationY = 0f
        card.rotation = 0f
        stampKeep.alpha = 0f
        stampSkip.alpha = 0f
    }

    private fun duration(ms: Long): String {
        val s = ms / 1000
        return String.format(Locale.FRANCE, "%d:%02d", s / 60, s % 60)
    }

    private fun sizeLabel(b: Long): String = when {
        b >= 1_048_576 -> String.format(Locale.FRANCE, "%.1f Mo", b / 1_048_576.0)
        else -> String.format(Locale.FRANCE, "%d Ko", b / 1024)
    }

    companion object {
        const val EXTRA_IDS = "ids"
    }
}
