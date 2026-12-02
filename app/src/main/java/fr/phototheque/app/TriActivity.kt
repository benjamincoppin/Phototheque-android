package fr.phototheque.app

import android.app.Activity
import android.app.Dialog
import android.content.ClipData
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.MediaStore
import android.util.LruCache
import android.view.DragEvent
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Tri en deux colonnes : à gauche les photos avec des personnes (envoyées), à droite les autres (ignorées).
 * Les visages sont reconnus pendant l'analyse et les prénoms proposés comme tags.
 * Toucher une photo la change de colonne ; appui long pour la glisser ; ⤢ pour la voir en grand.
 */
class TriActivity : AppCompatActivity() {

    private class Item(val m: MediaItem) {
        var col = LEFT
        var done = false
        var analyzed = false
        var faces: List<Face> = emptyList()
        val extra = LinkedHashSet<Int>()
    }

    private sealed class Row {
        class Header(val key: String, val label: String, val ids: List<Int>, val count: Int) : Row()
        class Tile(val item: Item) : Row()
    }

    private val items = ArrayList<Item>()
    private var tags: List<NamedItem> = emptyList()
    private var folders: List<NamedItem> = emptyList()
    private var lotFolder = 0
    private var lotTag = 0
    private var analyzer: FaceAnalyzer? = null
    private var analyzeJob: Job? = null
    private var engineMsg = ""
    private var sending = false
    private lateinit var db: LocalDb

    private lateinit var root: FrameLayout
    private lateinit var status: TextView
    private lateinit var progress: LinearProgressIndicator
    private lateinit var leftTitle: TextView
    private lateinit var rightTitle: TextView
    private lateinit var btnSend: MaterialButton
    private lateinit var chkDelete: CheckBox
    private val adapters = arrayOfNulls<ColAdapter>(2)
    private val thumbs = LruCache<Long, Bitmap>(240)

    private val deleteLauncher = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        if (res.resultCode != Activity.RESULT_OK) Toast.makeText(this, "Suppression annulée : les « Autres » restent sur le téléphone.", Toast.LENGTH_LONG).show()
        goUpload()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        db = LocalDb.get(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        buildUi()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { leave() }
        })
        val ids = intent.getLongArrayExtra(EXTRA_IDS)
        lifecycleScope.launch {
            val list = withContext(Dispatchers.IO) { if (ids != null) MediaRepo.byIds(this@TriActivity, ids) else MediaRepo.newItems(this@TriActivity) }
            if (list.isEmpty()) {
                status.text = "Rien de nouveau à trier."
                btnSend.text = "Fermer"
                btnSend.isEnabled = true
                btnSend.setOnClickListener { finish() }
                return@launch
            }
            // Analyses déjà faites lors d'un tri précédent
            val cache = withContext(Dispatchers.IO) { db.analysisFor(list.map { it.id }) }
            list.forEach { m ->
                val item = Item(m)
                if (m.isVideo) { item.done = true; item.col = LEFT }
                else cache[m.id]?.let { c -> Analysis.parse(c) }?.let { a -> applyAnalysis(item, a) }
                items.add(item)
            }
            refresh()
            try {
                val meta = Api.meta()
                folders = meta.folders
                tags = meta.tags
                lotFolder = Prefs.stickyFolderId.takeIf { id -> folders.any { f -> f.id == id } } ?: 0
            } catch (_: Exception) { }
            refresh()
            startAnalysis()
        }
    }

    override fun onDestroy() {
        analyzeJob?.cancel()
        analyzer?.stop()
        super.onDestroy()
    }

    // ---------- Analyse ----------

    private fun applyAnalysis(it: Item, a: Analysis) {
        it.faces = a.faces
        it.col = if (a.people) LEFT else RIGHT
        it.done = true
        it.analyzed = true
    }

    private fun startAnalysis() {
        val todo = items.filter { !it.done }
        if (todo.isEmpty()) { refresh(); return }
        analyzeJob = lifecycleScope.launch {
            engineMsg = "Préparation de la reconnaissance des visages…"
            refresh()
            val an = FaceAnalyzer(this@TriActivity, root)
            analyzer = an
            val ready = an.start()
            if (ready.tags.isNotEmpty()) tags = ready.tags
            engineMsg = when {
                !ready.ok -> "Reconnaissance indisponible (${ready.error}) : tout est placé à gauche, trie à la main."
                ready.people == 0 -> "Aucune personne connue pour l’instant : identifie quelques visages dans « Personnes » (site) pour avoir des prénoms suggérés."
                else -> ""
            }
            val started = System.currentTimeMillis()
            var n = 0
            for (it in todo) {
                if (!ready.ok) { it.done = true; it.col = LEFT; continue }
                val a = an.analyze(it.m.uri, it.m.takenMs)
                if (a != null) {
                    applyAnalysis(it, a)
                    withContext(Dispatchers.IO) { db.saveAnalysis(it.m.id, a.toJson()) }
                } else { it.done = true; it.col = LEFT }
                n++
                val left = todo.size - n
                val perItem = (System.currentTimeMillis() - started) / n
                eta = if (left > 0) maxOf(1, ((left * perItem) / 60000).toInt()) else 0
                refresh()
            }
            an.stop()
            analyzer = null
            refresh()
        }
    }

    private var eta = 0

    // ---------- Interface ----------

    private fun dp(v: Float): Int = AlbumUi.dp(this, v)
    private fun color(id: Int) = ContextCompat.getColor(this, id)

    private fun buildUi() {
        root = FrameLayout(this).apply { setBackgroundColor(color(R.color.bg)); fitsSystemWindows = true }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(col, FrameLayout.LayoutParams(-1, -1))

        col.addView(topBar("Trier les photos") { leave() })
        status = TextView(this).apply {
            setTextColor(color(R.color.muted)); textSize = 13f
            setPadding(dp(16f), 0, dp(16f), dp(6f))
            text = "Chargement…"
        }
        col.addView(status)
        progress = LinearProgressIndicator(this).apply { max = 100; isIndeterminate = false; setPadding(dp(16f), 0, dp(16f), dp(6f)) }
        col.addView(progress)

        val cols = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(6f), 0, dp(6f), 0) }
        col.addView(cols, LinearLayout.LayoutParams(-1, 0, 1f))
        leftTitle = columnTitle("👤 Avec personnes")
        rightTitle = columnTitle("🖼 Autres")
        cols.addView(column(LEFT, leftTitle), LinearLayout.LayoutParams(0, -1, 1f))
        cols.addView(column(RIGHT, rightTitle), LinearLayout.LayoutParams(0, -1, 1f))

        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16f), dp(8f), dp(16f), dp(12f))
            setBackgroundColor(color(R.color.surface))
        }
        chkDelete = CheckBox(this).apply {
            text = "Supprimer aussi les « Autres » du téléphone"
            setTextColor(color(R.color.text)); textSize = 13f
        }
        bottom.addView(chkDelete)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val btnOpt = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "Dossier / tag"
            setOnClickListener { chooseLot() }
        }
        row.addView(btnOpt, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8f) })
        btnSend = MaterialButton(this).apply { text = "Envoyer"; isEnabled = false; setOnClickListener { send() } }
        row.addView(btnSend, LinearLayout.LayoutParams(0, -2, 1f))
        bottom.addView(row)
        col.addView(bottom)
        setContentView(root)
    }

    private fun columnTitle(t: String) = TextView(this).apply {
        text = t
        setTextColor(color(R.color.text)); textSize = 15f; typeface = Typeface.DEFAULT_BOLD
        setPadding(dp(8f), dp(6f), dp(4f), dp(6f))
    }

    private fun column(which: Int, title: TextView): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(14f).toFloat()
                setColor(color(if (which == LEFT) R.color.surface else R.color.bg))
                setStroke(dp(1f), color(R.color.line))
            }
            setPadding(dp(4f), dp(2f), dp(4f), 0)
        }
        box.addView(title)
        val rv = RecyclerView(this).apply { clipToPadding = false; setPadding(0, 0, 0, dp(12f)) }
        val adapter = ColAdapter(which)
        adapters[which] = adapter
        val glm = GridLayoutManager(this, 2)
        glm.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int): Int = if (adapter.rows.getOrNull(position) is Row.Header) 2 else 1
        }
        rv.layoutManager = glm
        rv.adapter = adapter
        box.addView(rv, LinearLayout.LayoutParams(-1, 0, 1f))
        // Dépôt d'une photo glissée depuis l'autre colonne
        box.setOnDragListener { v, ev ->
            when (ev.action) {
                DragEvent.ACTION_DRAG_STARTED -> ev.clipDescription?.label == "tri"
                DragEvent.ACTION_DRAG_ENTERED -> { v.alpha = 0.75f; true }
                DragEvent.ACTION_DRAG_EXITED, DragEvent.ACTION_DRAG_ENDED -> { v.alpha = 1f; true }
                DragEvent.ACTION_DROP -> {
                    v.alpha = 1f
                    val idx = ev.clipData?.getItemAt(0)?.text?.toString()?.toIntOrNull()
                    if (idx != null) items.getOrNull(idx)?.let { move(it, which) }
                    true
                }
                else -> true
            }
        }
        return FrameLayout(this).apply { setPadding(dp(3f), 0, dp(3f), dp(6f)); addView(box, FrameLayout.LayoutParams(-1, -1)) }
    }

    private fun tagName(id: Int) = tags.firstOrNull { it.id == id }?.name ?: "?"

    /** Groupe d'une photo de la colonne de gauche : selon les personnes suggérées. */
    private fun groupOf(it: Item): Triple<String, String, List<Int>> {
        if (!it.done) return Triple("wait", "Analyse en cours…", emptyList())
        if (it.m.isVideo) return Triple("video", "🎬 Vidéos", emptyList())
        val ids = it.faces.filter { f -> f.sug != 0 }.map { f -> f.sug }.distinct().sorted()
        if (ids.isEmpty()) return Triple("unknown", if (it.faces.isNotEmpty()) "Non reconnues" else if (it.analyzed) "Ajoutées à la main" else "Non analysées", emptyList())
        return Triple("p" + ids.joinToString("-"), ids.joinToString(" et ") { id -> tagName(id) }, ids)
    }

    private fun groupOrder(key: String) = when { key == "wait" -> 0; key.startsWith("p") -> 1; key == "unknown" -> 2; else -> 3 }

    private fun refresh() {
        if (isFinishing) return
        // Colonne de gauche, regroupée par personne
        val left = items.filter { it.col == LEFT }
        val groups = LinkedHashMap<String, MutableList<Item>>()
        val labels = HashMap<String, Pair<String, List<Int>>>()
        left.forEach { it ->
            val (k, l, ids) = groupOf(it)
            groups.getOrPut(k) { ArrayList() }.add(it)
            labels[k] = l to ids
        }
        val keys = groups.keys.sortedWith(compareBy<String>({ groupOrder(it) }, { -(groups[it]?.size ?: 0) }))
        val lrows = ArrayList<Row>()
        for (k in keys) {
            val g = groups[k] ?: continue
            val (l, ids) = labels[k] ?: ("" to emptyList())
            lrows.add(Row.Header(k, l, ids, g.size))
            g.forEach { lrows.add(Row.Tile(it)) }
        }
        adapters[LEFT]?.set(lrows)
        adapters[RIGHT]?.set(items.filter { it.col == RIGHT }.map { Row.Tile(it) })

        leftTitle.text = "👤 Avec personnes · ${left.size}"
        rightTitle.text = "🖼 Autres · ${items.size - left.size}"
        val done = items.count { it.done }
        progress.progress = if (items.isEmpty()) 0 else done * 100 / items.size
        val base = when {
            items.isEmpty() -> "Chargement…"
            done < items.size -> "Analyse $done / ${items.size}" + (if (eta > 0) " · environ $eta min" else "")
            else -> "Analyse terminée : ${items.size} élément(s). Touche une photo pour la changer de colonne."
        }
        val showMsg = engineMsg.isNotEmpty() && !(done == items.size && engineMsg.startsWith("Préparation"))
        status.text = if (showMsg) "$base\n$engineMsg" else base
        if (!sending) {
            val n = left.count { it.done }
            btnSend.isEnabled = n > 0 || items.any { it.done && it.col == RIGHT }
            btnSend.text = if (n > 0) "Envoyer les $n" else "Terminer"
        }
    }

    private fun move(it: Item, to: Int) {
        if (!it.done || it.col == to) return
        it.col = to
        refresh()
    }

    // ---------- Adaptateur d'une colonne ----------

    private inner class ColAdapter(val which: Int) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        var rows: List<Row> = emptyList()
        fun set(r: List<Row>) { rows = r; notifyDataSetChanged() }
        override fun getItemCount() = rows.size
        override fun getItemViewType(position: Int) = if (rows[position] is Row.Header) 0 else 1

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val v: View = if (viewType == 0) LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(6f), dp(10f), dp(4f), dp(4f))
                layoutParams = RecyclerView.LayoutParams(-1, -2)
            } else LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(3f), dp(3f), dp(3f), dp(5f))
                layoutParams = RecyclerView.LayoutParams(-1, -2)
            }
            return object : RecyclerView.ViewHolder(v) {}
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val box = holder.itemView as LinearLayout
            box.removeAllViews()
            when (val r = rows[position]) {
                is Row.Header -> bindHeader(box, r)
                is Row.Tile -> bindTile(box, r.item)
            }
        }
    }

    private fun bindHeader(box: LinearLayout, h: Row.Header) {
        box.addView(TextView(this).apply {
            text = "${h.label} · ${h.count}"
            setTextColor(color(R.color.text)); textSize = 13f; typeface = Typeface.DEFAULT_BOLD
        })
        if (h.ids.isNotEmpty()) {
            val inGroup = items.filter { it.col == LEFT && groupOf(it).first == h.key }
            val pending = h.ids.filter { id -> inGroup.any { it.faces.any { f -> f.sug == id && !f.on } } }
            if (pending.isNotEmpty()) box.addView(TextView(this).apply {
                text = "✓ Valider " + pending.joinToString(" et ") { tagName(it) } + " pour tout le groupe"
                setTextColor(color(R.color.blue)); textSize = 12f
                setPadding(0, dp(2f), 0, dp(2f))
                setOnClickListener {
                    inGroup.forEach { it.faces.forEach { f -> if (f.sug in pending) f.on = true } }
                    refresh()
                }
            })
        }
    }

    private fun bindTile(box: LinearLayout, it: Item) {
        val frame = SquareFrame(this)
        val img = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply { cornerRadius = dp(8f).toFloat(); setColor(color(R.color.surface2)) }
            clipToOutline = true
            alpha = if (it.done) 1f else 0.45f
        }
        frame.addView(img, FrameLayout.LayoutParams(-1, -1))
        loadThumb(it.m, img)
        val zoom = TextView(this).apply {
            text = "⤢"; setTextColor(Color.WHITE); textSize = 15f; gravity = Gravity.CENTER
            background = GradientDrawable().apply { cornerRadius = dp(7f).toFloat(); setColor(Color.parseColor("#99000000")) }
            contentDescription = "Voir en grand"
            setOnClickListener { _ -> openViewer(it) }
        }
        frame.addView(zoom, FrameLayout.LayoutParams(dp(30f), dp(30f), Gravity.TOP or Gravity.END).apply { setMargins(0, dp(4f), dp(4f), 0) })
        val badge = when { !it.done -> "analyse…"; it.m.isVideo -> "▶ vidéo"; else -> "" }
        if (badge.isNotEmpty()) frame.addView(TextView(this).apply {
            text = badge; setTextColor(Color.WHITE); textSize = 10f
            background = GradientDrawable().apply { cornerRadius = dp(5f).toFloat(); setColor(Color.parseColor("#A6000000")) }
            setPadding(dp(5f), dp(1f), dp(5f), dp(1f))
        }, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply { setMargins(dp(4f), 0, 0, dp(4f)) })
        frame.setOnClickListener { _ -> move(it, if (it.col == LEFT) RIGHT else LEFT) }
        frame.setOnLongClickListener { v ->
            if (!it.done) return@setOnLongClickListener false
            val data = ClipData.newPlainText("tri", items.indexOf(it).toString())
            v.startDragAndDrop(data, View.DragShadowBuilder(v), null, 0)
            true
        }
        frame.contentDescription = it.m.name + if (it.col == LEFT) " : sera envoyée. Toucher pour ne pas l’envoyer." else " : ne sera pas envoyée. Toucher pour l’envoyer."
        box.addView(frame)
        if (it.col == LEFT && it.done) box.addView(chips(it) { refresh() })
    }

    /** Prénoms suggérés (cochés ✓ ou à confirmer ?), tags ajoutés à la main, et « + ». */
    private fun chips(it: Item, onChange: () -> Unit): ChipGroup {
        val g = ChipGroup(this).apply { chipSpacingHorizontal = dp(4f); chipSpacingVertical = dp(3f); setPadding(0, dp(3f), 0, 0) }
        // Petites étiquettes compactes (les puces Material sont trop larges pour une demi-colonne)
        fun chip(label: String, on: Boolean, maybe: Boolean, click: () -> Unit) = TextView(this).apply {
            text = label; textSize = 11.5f; typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            setPadding(dp(7f), dp(3f), dp(7f), dp(3f))
            setTextColor(color(if (on) R.color.on_blue else if (maybe) R.color.orange else R.color.text))
            background = GradientDrawable().apply {
                cornerRadius = dp(12f).toFloat()
                setColor(color(if (on) R.color.blue else R.color.surface2))
                if (!on) setStroke(dp(1f), color(if (maybe) R.color.orange else R.color.line))
            }
            minHeight = dp(26f)
            gravity = Gravity.CENTER
            setOnClickListener { click() }
        }
        it.faces.forEach { f ->
            if (f.sug == 0) return@forEach
            g.addView(chip(tagName(f.sug) + if (f.on) " ✓" else " ?", f.on, !f.on) { f.on = !f.on; onChange() })
        }
        it.extra.forEach { id -> g.addView(chip(tagName(id) + " ×", true, false) { it.extra.remove(id); onChange() }) }
        g.addView(chip("+", false, false) { pickTag { id -> addTag(it, id); onChange() } })
        return g
    }

    private fun addTag(it: Item, id: Int) {
        val f = it.faces.firstOrNull { f -> f.sug == id }
        if (f != null) f.on = true else it.extra.add(id)
        if (it.col != LEFT) it.col = LEFT
    }

    private fun loadThumb(m: MediaItem, img: ImageView) {
        img.tag = m.id
        val cached = thumbs.get(m.id)
        if (cached != null) { img.setImageBitmap(cached); return }
        img.setImageDrawable(null)
        lifecycleScope.launch {
            val b = withContext(Dispatchers.IO) { MediaRepo.thumbnail(this@TriActivity, m.uri, 280) }
            if (b != null) {
                thumbs.put(m.id, b)
                if (img.tag == m.id) img.setImageBitmap(b)
            }
        }
    }

    // ---------- Photo en grand ----------

    private fun openViewer(start: Item) {
        val d = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        var cur = start
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.BLACK); gravity = Gravity.CENTER_HORIZONTAL }
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12f), dp(12f), dp(12f), 0) }
        val name = TextView(this).apply { setTextColor(color(R.color.muted)); textSize = 13f }
        top.addView(name, LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(ImageButton(this).apply {
            setImageResource(R.drawable.ic_close); setColorFilter(Color.WHITE); setBackgroundResource(R.drawable.bg_circle_plain)
            contentDescription = "Fermer"
            setOnClickListener { d.dismiss() }
        }, LinearLayout.LayoutParams(dp(44f), dp(44f)))
        box.addView(top)
        val img = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        box.addView(img, LinearLayout.LayoutParams(-1, 0, 1f))
        val chipBox = FrameLayout(this).apply { setPadding(dp(12f), dp(6f), dp(12f), 0) }
        box.addView(chipBox)
        val btns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(12f), dp(8f), dp(12f), dp(16f)) }
        val prev = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply { text = "‹" }
        val sendB = MaterialButton(this).apply { text = "Envoyer" }
        val skipB = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply { text = "Ne pas envoyer" }
        val next = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply { text = "›" }
        btns.addView(prev, LinearLayout.LayoutParams(dp(52f), -2))
        btns.addView(sendB, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(6f), 0, dp(3f), 0) })
        btns.addView(skipB, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(3f), 0, dp(6f), 0) })
        btns.addView(next, LinearLayout.LayoutParams(dp(52f), -2))
        box.addView(btns)
        d.setContentView(box)

        // Ordre d'affichage : comme à l'écran (gauche puis droite)
        fun order(): List<Item> = (adapters[LEFT]?.rows.orEmpty() + adapters[RIGHT]?.rows.orEmpty()).filterIsInstance<Row.Tile>().map { it.item }
        fun show() {
            name.text = cur.m.name
            img.setImageDrawable(null)
            val target = cur
            lifecycleScope.launch {
                val b = withContext(Dispatchers.IO) { MediaRepo.decodeScaled(this@TriActivity, target.m.uri, 1600, target.m.isVideo) }
                if (cur === target) img.setImageBitmap(b)
            }
            chipBox.removeAllViews()
            if (cur.col == LEFT && cur.done) chipBox.addView(chips(cur) { refresh(); show() })
            sendB.isEnabled = cur.col != LEFT && cur.done
            skipB.isEnabled = cur.col != RIGHT && cur.done
            sendB.text = if (cur.col == LEFT) "✓ Envoyée" else "Envoyer"
            skipB.text = if (cur.col == RIGHT) "✓ Pas envoyée" else "Ne pas envoyer"
        }
        sendB.setOnClickListener { move(cur, LEFT); show() }
        skipB.setOnClickListener { move(cur, RIGHT); show() }
        prev.setOnClickListener { val o = order(); val k = o.indexOf(cur); if (k > 0) { cur = o[k - 1]; show() } }
        next.setOnClickListener { val o = order(); val k = o.indexOf(cur); if (k >= 0 && k < o.size - 1) { cur = o[k + 1]; show() } }
        show()
        d.show()
    }

    // ---------- Tags et dossier ----------

    private fun pickTag(onPick: (Int) -> Unit) {
        val names = tags.map { it.name } + "+ Nouveau tag…"
        MaterialAlertDialogBuilder(this)
            .setTitle("Ajouter un tag")
            .setItems(names.toTypedArray()) { _, which ->
                if (which < tags.size) onPick(tags[which].id)
                else askText("Nouveau tag", "Prénom, lieu, événement…") { n ->
                    lifecycleScope.launch {
                        try {
                            val id = Api.createTag(n)
                            tags = tags + NamedItem(id, n)
                            onPick(id)
                        } catch (e: Exception) { Toast.makeText(this@TriActivity, "Impossible de créer le tag : ${e.message}", Toast.LENGTH_LONG).show() }
                    }
                }
            }
            .setNegativeButton("Annuler", null)
            .show()
    }

    private fun chooseLot() {
        val fNames = listOf("Aucun dossier") + folders.map { "📁 " + it.name }
        val tNames = listOf("Aucun tag") + tags.map { it.name }
        MaterialAlertDialogBuilder(this)
            .setTitle("Dossier pour tout l’envoi")
            .setSingleChoiceItems(fNames.toTypedArray(), folders.indexOfFirst { it.id == lotFolder } + 1) { dlg, which ->
                lotFolder = if (which == 0) 0 else folders[which - 1].id
                dlg.dismiss()
                MaterialAlertDialogBuilder(this)
                    .setTitle("Tag pour tout l’envoi")
                    .setSingleChoiceItems(tNames.toTypedArray(), tags.indexOfFirst { it.id == lotTag } + 1) { d2, w2 ->
                        lotTag = if (w2 == 0) 0 else tags[w2 - 1].id
                        d2.dismiss()
                        val parts = listOfNotNull(folders.firstOrNull { it.id == lotFolder }?.name?.let { "dossier « $it »" }, tags.firstOrNull { it.id == lotTag }?.name?.let { "tag « $it »" })
                        Toast.makeText(this, if (parts.isEmpty()) "Ni dossier ni tag pour l’envoi." else "Pour tout l’envoi : " + parts.joinToString(" et "), Toast.LENGTH_LONG).show()
                    }
                    .show()
            }
            .setNegativeButton("Annuler", null)
            .show()
    }

    private fun askText(title: String, hint: String, onOk: (String) -> Unit) {
        val input = EditText(this).apply { this.hint = hint; setSingleLine() }
        val wrap = FrameLayout(this).apply { setPadding(dp(20f), dp(8f), dp(20f), 0); addView(input) }
        MaterialAlertDialogBuilder(this).setTitle(title).setView(wrap)
            .setNegativeButton("Annuler", null)
            .setPositiveButton("OK") { _, _ -> input.text.toString().trim().takeIf { it.isNotEmpty() }?.let(onOk) }
            .show()
    }

    // ---------- Envoi ----------

    private fun facesJson(it: Item): String {
        if (it.faces.isEmpty()) return ""
        val arr = JSONArray()
        it.faces.forEach { f ->
            val s = f.json
            val o = JSONObject()
            for (k in listOf("x", "y", "w", "h", "d", "age")) if (s.has(k)) o.put(k, s.get(k))
            if (f.on && f.sug != 0) o.put("tag", f.sug)
            else if (f.sug != 0) { o.put("sug", f.sug); if (!s.isNull("alt")) o.put("alt", s.opt("alt")); if (!s.isNull("score")) o.put("score", s.opt("score")) }
            arr.put(o)
        }
        return arr.toString()
    }

    private fun send() {
        val waiting = items.count { !it.done }
        if (waiting > 0) {
            MaterialAlertDialogBuilder(this)
                .setTitle("Analyse pas terminée")
                .setMessage("$waiting élément(s) ne sont pas encore analysés. Ils resteront à trier la prochaine fois. Envoyer maintenant les photos de gauche ?")
                .setNegativeButton("Attendre", null)
                .setPositiveButton("Envoyer") { _, _ -> commit() }
                .show()
        } else commit()
    }

    private fun commit() {
        sending = true
        analyzeJob?.cancel()
        btnSend.isEnabled = false
        btnSend.text = "Préparation…"
        val folderList = if (lotFolder != 0) listOf(lotFolder) else emptyList()
        if (lotFolder != 0) { Prefs.stickyFolderId = lotFolder; Prefs.stickyFolderName = folders.firstOrNull { it.id == lotFolder }?.name ?: "" }
        val others = ArrayList<MediaItem>()
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                for (it in items) {
                    if (!it.done) continue
                    if (it.col == LEFT) {
                        val t = LinkedHashSet<Int>()
                        if (lotTag != 0) t.add(lotTag)
                        t.addAll(it.extra)
                        it.faces.forEach { f -> if (f.on && f.sug != 0) t.add(f.sug) }
                        db.keep(it.m, t.toList(), folderList, facesJson(it))
                    } else {
                        db.ignore(it.m.id)
                        others.add(it.m)
                    }
                }
            }
            if (chkDelete.isChecked && others.isNotEmpty()) {
                try {
                    val pi = MediaStore.createDeleteRequest(contentResolver, others.map { it.uri })
                    deleteLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
                    return@launch
                } catch (e: Exception) {
                    Toast.makeText(this@TriActivity, "Suppression impossible : ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
            goUpload()
        }
    }

    private fun goUpload() {
        if (items.any { it.done && it.col == LEFT }) startActivity(Intent(this, UploadActivity::class.java))
        finish()
    }

    private fun leave() {
        if (items.any { it.done } && !sending) {
            MaterialAlertDialogBuilder(this)
                .setTitle("Quitter sans envoyer ?")
                .setMessage("Le tri n’est pas enregistré : ces photos te seront reproposées la prochaine fois (l’analyse, elle, est gardée).")
                .setNegativeButton("Rester", null)
                .setPositiveButton("Quitter") { _, _ -> finish() }
                .show()
        } else finish()
    }

    companion object {
        const val EXTRA_IDS = "ids"
        private const val LEFT = 0
        private const val RIGHT = 1
    }
}
