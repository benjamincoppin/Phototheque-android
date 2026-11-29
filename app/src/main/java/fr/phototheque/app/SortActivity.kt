package fr.phototheque.app

import android.annotation.SuppressLint
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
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

/** Tri du soir : un élément à la fois, glisser à droite pour garder, à gauche pour ignorer. */
class SortActivity : AppCompatActivity() {

    private var items: List<MediaItem> = emptyList()
    private var index = 0
    private var kept = 0
    private val history = ArrayList<Pair<Int, Boolean>>() // (index, gardé ?)
    private var meta = Meta(emptyList(), emptyList())
    private var folderId = 0
    private var folderName = ""
    private var loadJob: Job? = null
    private lateinit var db: LocalDb

    private lateinit var card: FrameLayout
    private lateinit var photo: ImageView
    private lateinit var tagGroup: ChipGroup
    private lateinit var stampKeep: TextView
    private lateinit var stampSkip: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_sort)
        db = LocalDb.get(this)
        card = findViewById(R.id.card)
        photo = findViewById(R.id.photo)
        tagGroup = findViewById(R.id.tags)
        stampKeep = findViewById(R.id.stampKeep)
        stampSkip = findViewById(R.id.stampSkip)
        folderId = Prefs.stickyFolderId
        folderName = Prefs.stickyFolderName

        findViewById<ImageButton>(R.id.btnBack).setOnClickListener { finish() }
        findViewById<ImageButton>(R.id.btnKeep).setOnClickListener { decide(true) }
        findViewById<ImageButton>(R.id.btnSkip).setOnClickListener { decide(false) }
        findViewById<ImageButton>(R.id.btnUndo).setOnClickListener { undo() }
        findViewById<MaterialButton>(R.id.btnFolder).setOnClickListener { chooseFolder() }
        findViewById<TextView>(R.id.btnKeepAll).setOnClickListener { keepAll() }
        findViewById<MaterialButton>(R.id.btnUpload).setOnClickListener {
            startActivity(Intent(this, UploadActivity::class.java))
            finish()
        }
        findViewById<MaterialButton>(R.id.btnDoneUndo).setOnClickListener { undo() }
        findViewById<MaterialButton>(R.id.btnDoneHome).setOnClickListener { finish() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { finish() }
        })
        setupSwipe()
        updateFolderButton()

        lifecycleScope.launch {
            items = withContext(Dispatchers.IO) { MediaRepo.newItems(this@SortActivity) }
            try {
                meta = Api.meta()
                if (folderId != 0 && meta.folders.none { it.id == folderId }) { folderId = 0; folderName = "" }
                updateFolderButton()
            } catch (e: Exception) {
                Toast.makeText(this@SortActivity, "Serveur injoignable : les tags seront indisponibles pour ce tri.", Toast.LENGTH_LONG).show()
            }
            buildTagChips()
            show()
        }
    }

    // ---------- Affichage ----------

    private fun show() {
        val sortPane = findViewById<View>(R.id.sortPane)
        val donePane = findViewById<View>(R.id.donePane)
        if (index >= items.size) {
            sortPane.visibility = View.GONE
            donePane.visibility = View.VISIBLE
            val pending = db.pendingCount()
            findViewById<TextView>(R.id.doneTitle).text = if (items.isEmpty()) "Rien à trier" else "Tri terminé"
            findViewById<TextView>(R.id.doneText).text =
                if (items.isEmpty()) "Aucune nouvelle photo depuis le dernier tri." else "$kept élément(s) gardé(s) sur ${items.size}."
            val up = findViewById<MaterialButton>(R.id.btnUpload)
            up.visibility = if (pending > 0) View.VISIBLE else View.GONE
            up.text = "Envoyer maintenant ($pending)"
            findViewById<MaterialButton>(R.id.btnDoneUndo).visibility = if (history.isNotEmpty()) View.VISIBLE else View.GONE
            return
        }
        sortPane.visibility = View.VISIBLE
        donePane.visibility = View.GONE
        val m = items[index]
        findViewById<TextView>(R.id.position).text = "${index + 1} sur ${items.size} · $kept gardé(s)"
        findViewById<LinearProgressIndicator>(R.id.progress).setProgressCompat(((index) * 100) / maxOf(1, items.size), true)
        findViewById<TextView>(R.id.kind).text = when {
            m.isVideo -> "VIDÉO · " + duration(m.durationMs)
            m.name.startsWith("Screenshot", true) || m.name.contains("capture", true) -> "CAPTURE"
            else -> "PHOTO"
        }
        findViewById<TextView>(R.id.size).text = sizeLabel(m.size)
        findViewById<ImageView>(R.id.playIcon).visibility = if (m.isVideo) View.VISIBLE else View.GONE
        val date = SimpleDateFormat("EEEE d MMM yyyy · HH:mm", Locale.FRANCE).format(Date(m.takenMs))
        findViewById<TextView>(R.id.date).text = date.replaceFirstChar { it.uppercase() } + if (m.width > 0) "\n${m.width} × ${m.height}" else ""
        for (i in 0 until tagGroup.childCount) {
            val c = tagGroup.getChildAt(i)
            if (c is Chip && c.tag is Int) c.isChecked = false
        }
        resetCard()
        photo.setImageDrawable(null)
        loadJob?.cancel()
        loadJob = lifecycleScope.launch {
            val bmp = withContext(Dispatchers.IO) { MediaRepo.thumbnail(this@SortActivity, m.uri, 1440) }
            photo.setImageBitmap(bmp)
        }
    }

    private fun buildTagChips() {
        tagGroup.removeAllViews()
        for (t in meta.tags) {
            val chip = Chip(this).apply {
                text = t.name
                isCheckable = true
                tag = t.id
                chipBackgroundColor = ColorStateList(
                    arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                    intArrayOf(parse(t.color, "#3A2414"), Color.parseColor("#1A1D24"))
                )
                setTextColor(Color.parseColor("#F2F3F5"))
                chipStrokeWidth = 2f
                chipStrokeColor = ColorStateList.valueOf(Color.parseColor("#4A4F59"))
            }
            tagGroup.addView(chip)
        }
        val add = Chip(this).apply {
            text = "+ Tag"
            isCheckable = false
            setTextColor(Color.parseColor("#F2F3F5"))
            chipBackgroundColor = ColorStateList.valueOf(Color.TRANSPARENT)
            chipStrokeWidth = 2f
            chipStrokeColor = ColorStateList.valueOf(Color.parseColor("#4A4F59"))
            setOnClickListener { newTag() }
        }
        tagGroup.addView(add)
    }

    private fun parse(c: String, def: String): Int = try { Color.parseColor(if (c.isNotEmpty()) c else def) } catch (e: Exception) { Color.parseColor(def) }

    private fun selectedTags(): List<Int> {
        val out = ArrayList<Int>()
        for (i in 0 until tagGroup.childCount) {
            val c = tagGroup.getChildAt(i)
            if (c is Chip && c.isChecked && c.tag is Int) out.add(c.tag as Int)
        }
        return out
    }

    private fun updateFolderButton() {
        findViewById<MaterialButton>(R.id.btnFolder).text =
            if (folderId == 0) "Dossier : automatique (par date)" else "Dossier : $folderName (+ par date)"
    }

    // ---------- Décisions ----------

    private fun decide(keep: Boolean) {
        if (index >= items.size) return
        val m = items[index]
        if (keep) {
            db.keep(m, selectedTags(), if (folderId != 0) listOf(folderId) else emptyList())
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
            .setMessage("Les $left élément(s) restant(s) seront envoyés" + (if (folderId != 0) " dans le dossier « $folderName »" else "") + ", sans tag.")
            .setNegativeButton("Annuler", null)
            .setPositiveButton("Tout garder") { _, _ ->
                while (index < items.size) {
                    db.keep(items[index], emptyList(), if (folderId != 0) listOf(folderId) else emptyList())
                    history.add(index to true)
                    kept++
                    index++
                }
                show()
            }
            .show()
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
        val box = FrameLayout(this).apply { setPadding(48, 16, 48, 0); addView(input) }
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

    private fun newTag() = askText("Nouveau tag", "Prénom, lieu, événement…") { name ->
        lifecycleScope.launch {
            try {
                val id = Api.createTag(name)
                meta = Meta(meta.folders, meta.tags + NamedItem(id, name, "#C2560F"))
                val checked = selectedTags() + id
                buildTagChips()
                for (i in 0 until tagGroup.childCount) {
                    val c = tagGroup.getChildAt(i)
                    if (c is Chip && c.tag is Int && (c.tag as Int) in checked) c.isChecked = true
                }
            } catch (e: Exception) {
                Toast.makeText(this@SortActivity, "Impossible de créer le tag : ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    // ---------- Glisser ----------

    @SuppressLint("ClickableViewAccessibility")
    private fun setupSwipe() {
        var downX = 0f
        var downY = 0f
        card.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = ev.rawX; downY = ev.rawY; true }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downX
                    v.translationX = dx
                    v.translationY = (ev.rawY - downY) * 0.2f
                    v.rotation = dx / v.width * 12f
                    val ratio = (abs(dx) / (v.width * 0.3f)).coerceIn(0f, 1f)
                    stampKeep.alpha = if (dx > 0) ratio else 0f
                    stampSkip.alpha = if (dx < 0) ratio else 0f
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val dx = ev.rawX - downX
                    if (abs(dx) > v.width * 0.3f && ev.actionMasked == MotionEvent.ACTION_UP) {
                        val keep = dx > 0
                        v.animate().translationX(if (keep) v.width * 1.5f else -v.width * 1.5f).rotation(if (keep) 20f else -20f)
                            .setDuration(180).withEndAction { decide(keep) }.start()
                    } else {
                        if (abs(dx) < 10 && abs(ev.rawY - downY) < 10) v.performClick()
                        v.animate().translationX(0f).translationY(0f).rotation(0f).setDuration(150).start()
                        stampKeep.alpha = 0f
                        stampSkip.alpha = 0f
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
}
