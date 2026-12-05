package fr.phototheque.app

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.MediaStore
import android.util.LruCache
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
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
import kotlin.math.abs

/**
 * Tri photo par photo, en balayant : à droite on garde (envoyée), à gauche on écarte.
 * Les visages sont analysés en avance : chaque photo arrive avec la proposition automatique
 * (personne détectée ou non) et les prénoms suggérés, qui deviendront des tags.
 */
class TriActivity : AppCompatActivity() {

    private class Item(val m: MediaItem) {
        var auto = KEEP          // proposition automatique
        var decision = 0         // 0 = pas encore trié, KEEP ou SKIP
        var done = false         // analyse terminée (ou inutile : vidéo)
        var faces: List<Face> = emptyList()
        val extra = LinkedHashSet<Int>()
    }

    private val items = ArrayList<Item>()
    private val history = ArrayList<Int>()   // ordre des choix, pour « annuler »
    private var cur = 0
    private var tags: List<NamedItem> = emptyList()
    private var folders: List<NamedItem> = emptyList()
    private var lotFolder = 0
    private var lotTag = 0
    private var analyzer: FaceAnalyzer? = null
    private var analyzeJob: Job? = null
    private var engineMsg = ""
    private var analyzedCount = 0
    private var sending = false
    private lateinit var db: LocalDb

    private lateinit var root: FrameLayout
    private lateinit var title: TextView
    private lateinit var status: TextView
    private lateinit var progress: LinearProgressIndicator
    private lateinit var sortBox: LinearLayout
    private lateinit var card: FrameLayout
    private lateinit var image: ImageView
    private lateinit var keepLabel: TextView
    private lateinit var skipLabel: TextView
    private lateinit var badge: TextView
    private lateinit var chipBox: FrameLayout
    private lateinit var btnAuto: TextView
    private lateinit var summary: LinearLayout
    private lateinit var sumText: TextView
    private lateinit var chkDelete: CheckBox
    private lateinit var btnSend: MaterialButton
    private lateinit var btnUndo: ImageButton
    private val bitmaps = LruCache<Long, Bitmap>(6)
    private lateinit var videoView: android.view.TextureView
    private lateinit var muteBtn: TextView
    private var player: android.media.MediaPlayer? = null
    private var playing: Item? = null
    private var muted = true

    private val deleteLauncher = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        if (res.resultCode != Activity.RESULT_OK) Toast.makeText(this, "Suppression annulée : les photos écartées restent sur le téléphone.", Toast.LENGTH_LONG).show()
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
                sortBox.visibility = View.GONE
                summary.visibility = View.VISIBLE
                sumText.text = "Rien de nouveau à trier."
                chkDelete.visibility = View.GONE
                btnSend.text = "Fermer"
                btnSend.isEnabled = true
                btnSend.setOnClickListener { finish() }
                return@launch
            }
            // Analyses déjà faites lors d'un tri précédent
            val cache = withContext(Dispatchers.IO) { db.analysisFor(list.map { it.id }) }
            list.forEach { m ->
                val item = Item(m)
                if (m.isVideo) { item.done = true; item.auto = KEEP }
                else cache[m.id]?.let { c -> Analysis.parse(c) }?.let { a -> applyAnalysis(item, a) }
                items.add(item)
            }
            showCurrent()
            try {
                val meta = Api.meta()
                folders = meta.folders
                tags = meta.tags
                lotFolder = Prefs.stickyFolderId.takeIf { id -> folders.any { f -> f.id == id } } ?: 0
            } catch (_: Exception) { }
            showCurrent()
            startAnalysis()
        }
    }

    override fun onDestroy() {
        releasePlayer()
        analyzeJob?.cancel()
        analyzer?.stop()
        super.onDestroy()
    }

    // ---------- Analyse (en avance sur le tri) ----------

    private fun applyAnalysis(it: Item, a: Analysis) {
        it.faces = a.faces
        it.auto = if (a.people) KEEP else SKIP
        it.done = true
    }

    private fun startAnalysis() {
        val todo = items.filter { !it.done }
        analyzedCount = items.count { it.done }
        if (todo.isEmpty()) { updateStatus(); return }
        analyzeJob = lifecycleScope.launch {
            engineMsg = "Préparation de la reconnaissance des visages…"
            updateStatus()
            val an = FaceAnalyzer(this@TriActivity, root)
            analyzer = an
            val ready = an.start()
            if (ready.tags.isNotEmpty()) tags = ready.tags
            engineMsg = when {
                !ready.ok -> "Reconnaissance indisponible (${ready.error}) : trie à la main."
                ready.people == 0 -> "Aucune personne connue : identifie quelques visages dans « Personnes » (site) pour avoir des prénoms."
                else -> ""
            }
            for (it in todo) {
                if (!ready.ok) { it.done = true; it.auto = KEEP; analyzedCount++; continue }
                val a = an.analyze(it.m.uri, it.m.takenMs)
                if (a != null) {
                    applyAnalysis(it, a)
                    withContext(Dispatchers.IO) { db.saveAnalysis(it.m.id, a.toJson()) }
                } else { it.done = true; it.auto = KEEP }
                analyzedCount++
                // La photo affichée vient d'être analysée : on met à jour sa proposition et ses prénoms
                if (items.getOrNull(cur) === it) showCurrent() else updateStatus()
            }
            an.stop()
            analyzer = null
            updateStatus()
        }
    }

    // ---------- Interface ----------

    private fun dp(v: Float): Int = AlbumUi.dp(this, v)
    private fun color(id: Int) = ContextCompat.getColor(this, id)

    private fun pill(text: String, bg: Int) = TextView(this).apply {
        this.text = text; setTextColor(Color.WHITE); textSize = 13f; typeface = Typeface.DEFAULT_BOLD
        setPadding(dp(10f), dp(4f), dp(10f), dp(4f))
        background = GradientDrawable().apply { cornerRadius = dp(14f).toFloat(); setColor(bg) }
    }

    private fun roundButton(label: String, bg: Int, desc: String, click: () -> Unit) = TextView(this).apply {
        text = label; textSize = 30f; gravity = Gravity.CENTER; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(bg) }
        contentDescription = desc
        elevation = dp(4f).toFloat()
        setOnClickListener { click() }
    }

    private fun outlined(t: String, click: () -> Unit) = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
        text = t; setOnClickListener { click() }
    }

    private fun buildUi() {
        root = FrameLayout(this).apply { setBackgroundColor(color(R.color.bg)); fitsSystemWindows = true }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(col, FrameLayout.LayoutParams(-1, -1))

        // Barre du haut : retour, titre (position), annuler le dernier choix
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16f), dp(12f), dp(16f), dp(4f)) }
        bar.addView(ImageButton(this).apply {
            setImageResource(R.drawable.ic_back); setBackgroundResource(R.drawable.bg_circle_plain)
            contentDescription = "Retour"; setOnClickListener { leave() }
        }, LinearLayout.LayoutParams(dp(48f), dp(48f)))
        title = TextView(this).apply {
            text = "Trier les photos"; setTextColor(color(R.color.text)); textSize = 22f; typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(12f), 0, 0, 0)
        }
        bar.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        btnUndo = ImageButton(this).apply {
            setImageResource(R.drawable.ic_undo); setBackgroundResource(R.drawable.bg_circle_plain)
            contentDescription = "Annuler le dernier choix"; setOnClickListener { undo() }
            isEnabled = false; alpha = 0.4f
        }
        bar.addView(btnUndo, LinearLayout.LayoutParams(dp(48f), dp(48f)))
        col.addView(bar)
        status = TextView(this).apply { setTextColor(color(R.color.muted)); textSize = 13f; setPadding(dp(16f), 0, dp(16f), dp(6f)) }
        col.addView(status)
        progress = LinearProgressIndicator(this).apply { max = 100; setPadding(dp(16f), 0, dp(16f), dp(8f)) }
        col.addView(progress)

        // ----- Mode tri : une photo, à balayer -----
        sortBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(sortBox, LinearLayout.LayoutParams(-1, 0, 1f))

        card = FrameLayout(this).apply {
            background = GradientDrawable().apply { cornerRadius = dp(20f).toFloat(); setColor(Color.BLACK) }
            clipToOutline = true
            elevation = dp(6f).toFloat()
        }
        image = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        card.addView(image, FrameLayout.LayoutParams(-1, -1))
        // Aperçu des vidéos : lecture automatique, sans le son, en boucle
        videoView = android.view.TextureView(this).apply { visibility = View.GONE }
        card.addView(videoView, FrameLayout.LayoutParams(-1, -1))
        muteBtn = pill("🔇 Son", Color.parseColor("#B3000000")).apply {
            textSize = 14f; visibility = View.GONE
            setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
            setOnClickListener { muted = !muted; applyVolume() }
        }
        keepLabel = pill("GARDER ✓", Color.parseColor("#2E9E5B")).apply { textSize = 20f; alpha = 0f; rotation = -12f }
        card.addView(keepLabel, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply { setMargins(dp(18f), dp(22f), 0, 0) })
        skipLabel = pill("ÉCARTER ✗", Color.parseColor("#D64545")).apply { textSize = 20f; alpha = 0f; rotation = 12f }
        card.addView(skipLabel, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply { setMargins(0, dp(22f), dp(18f), 0) })
        badge = pill("", Color.parseColor("#B3000000"))
        card.addView(badge, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply { setMargins(dp(12f), 0, 0, dp(12f)) })
        card.addView(muteBtn, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dp(12f), dp(12f)) })
        sortBox.addView(card, LinearLayout.LayoutParams(-1, 0, 1f).apply { setMargins(dp(14f), dp(2f), dp(14f), dp(8f)) })
        attachSwipe()

        chipBox = FrameLayout(this).apply { setPadding(dp(16f), 0, dp(16f), 0) }
        sortBox.addView(chipBox)

        val btns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; setPadding(0, dp(10f), 0, dp(4f)) }
        btns.addView(roundButton("✗", Color.parseColor("#D64545"), "Écarter") { fling(SKIP) }, LinearLayout.LayoutParams(dp(68f), dp(68f)).apply { marginEnd = dp(48f) })
        btns.addView(roundButton("✓", Color.parseColor("#2E9E5B"), "Garder") { fling(KEEP) }, LinearLayout.LayoutParams(dp(68f), dp(68f)))
        sortBox.addView(btns)
        sortBox.addView(TextView(this).apply {
            text = "← écarter   ·   balaye la photo   ·   garder →"
            setTextColor(color(R.color.muted)); textSize = 12f; gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(-1, -2))
        btnAuto = TextView(this).apply {
            setTextColor(color(R.color.blue)); textSize = 14f; gravity = Gravity.CENTER; typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(16f), dp(10f), dp(16f), dp(14f))
            setOnClickListener { autoRest() }
        }
        sortBox.addView(btnAuto, LinearLayout.LayoutParams(-1, -2))

        // ----- Récapitulatif avant l'envoi -----
        summary = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20f), dp(20f), dp(20f), dp(20f)); visibility = View.GONE }
        sumText = TextView(this).apply { setTextColor(color(R.color.text)); textSize = 18f; setLineSpacing(0f, 1.25f) }
        summary.addView(sumText)
        chkDelete = CheckBox(this).apply {
            text = "Supprimer du téléphone les photos écartées"
            setTextColor(color(R.color.text)); textSize = 15f
        }
        summary.addView(chkDelete, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16f) })
        summary.addView(outlined("Dossier / tag pour tout l’envoi") { chooseLot() }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12f) })
        btnSend = MaterialButton(this).apply { text = "Envoyer"; setOnClickListener { commit() } }
        summary.addView(btnSend, LinearLayout.LayoutParams(-1, dp(56f)).apply { topMargin = dp(8f) })
        summary.addView(outlined("↩ Revenir à la dernière photo") { undo() }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8f) })
        col.addView(summary, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
    }

    /** Balayage de la carte : elle suit le doigt, s'incline, et part d'un côté si on va assez loin. */
    @SuppressLint("ClickableViewAccessibility")
    private fun attachSwipe() {
        var x0 = 0f
        var moving = false
        card.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> { x0 = ev.rawX; moving = false; v.animate().cancel(); true }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - x0
                    if (abs(dx) > dp(8f)) moving = true
                    v.translationX = dx
                    v.rotation = dx / 25f
                    val t = (abs(dx) / (v.width * 0.3f)).coerceIn(0f, 1f)
                    keepLabel.alpha = if (dx > 0) t else 0f
                    skipLabel.alpha = if (dx < 0) t else 0f
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val dx = ev.rawX - x0
                    when {
                        moving && dx > v.width * 0.28f -> fling(KEEP)
                        moving && dx < -v.width * 0.28f -> fling(SKIP)
                        else -> resetCard(true)
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun resetCard(animated: Boolean) {
        keepLabel.alpha = 0f; skipLabel.alpha = 0f
        if (animated) card.animate().translationX(0f).rotation(0f).setDuration(160).start()
        else { card.translationX = 0f; card.rotation = 0f }
    }

    private var flinging = false

    private fun fling(choice: Int) {
        val it = items.getOrNull(cur) ?: return
        if (flinging) return
        flinging = true
        if (choice == KEEP) keepLabel.alpha = 1f else skipLabel.alpha = 1f
        val w = card.width.toFloat().coerceAtLeast(400f)
        card.animate().translationX(if (choice == KEEP) w * 1.4f else -w * 1.4f).rotation(if (choice == KEEP) 18f else -18f)
            .setDuration(170).withEndAction {
                flinging = false
                decide(it, choice)
                resetCard(false)
            }.start()
    }

    private fun decide(it: Item, choice: Int) {
        it.decision = choice
        history.add(items.indexOf(it))
        nextUndecided()
    }

    private fun nextUndecided() {
        // La suivante dans l'ordre, sinon la première encore à trier
        val after = (cur + 1 until items.size).firstOrNull { items[it].decision == 0 }
        val i = after ?: items.indexOfFirst { it.decision == 0 }
        cur = if (i >= 0) i else items.size
        showCurrent()
    }

    private fun undo() {
        if (history.isEmpty()) return
        val i = history.removeAt(history.size - 1)
        items[i].decision = 0
        cur = i
        showCurrent()
    }

    /** Tout ce qui reste (et déjà analysé) suit la proposition automatique. */
    private fun autoRest() {
        val rest = items.filter { it.decision == 0 }
        val ready = rest.filter { it.done }
        if (ready.isEmpty()) { Toast.makeText(this, "Analyse en cours : patiente un instant.", Toast.LENGTH_SHORT).show(); return }
        val keep = ready.count { it.auto == KEEP }
        val waiting = rest.size - ready.size
        MaterialAlertDialogBuilder(this)
            .setTitle("Trier automatiquement ?")
            .setMessage("$keep photo(s) avec des personnes seront gardées et ${ready.size - keep} écartée(s)." +
                (if (waiting > 0) "\n\n$waiting ne sont pas encore analysées : tu les trieras ensuite à la main." else "") +
                "\n\nTu pourras revenir en arrière avec ↩.")
            .setNegativeButton("Annuler", null)
            .setPositiveButton("Trier") { _, _ ->
                ready.forEach { it.decision = it.auto; history.add(items.indexOf(it)) }
                nextUndecided()
            }
            .show()
    }

    private fun tagName(id: Int) = tags.firstOrNull { it.id == id }?.name ?: "?"

    private fun updateStatus() {
        if (isFinishing) return
        val decided = items.count { it.decision != 0 }
        val kept = items.count { it.decision == KEEP }
        progress.progress = if (items.isEmpty()) 0 else decided * 100 / items.size
        title.text = if (items.isEmpty()) "Trier les photos" else "Trier · ${minOf(decided + 1, items.size)} / ${items.size}"
        val analysis = if (analyzedCount < items.size) "Analyse $analyzedCount / ${items.size} · " else ""
        val msg = if (engineMsg.isNotEmpty() && !(analyzedCount >= items.size && engineMsg.startsWith("Préparation"))) "\n$engineMsg" else ""
        status.text = analysis + "Gardées $kept · Écartées ${decided - kept}" + msg
        btnUndo.isEnabled = history.isNotEmpty()
        btnUndo.alpha = if (history.isNotEmpty()) 1f else 0.4f
        val rest = items.count { it.decision == 0 }
        btnAuto.visibility = if (rest > 1) View.VISIBLE else View.GONE
        btnAuto.text = "Trier automatiquement les $rest restantes"
    }

    private fun showCurrent() {
        if (isFinishing) return
        updateStatus()
        val it = items.getOrNull(cur)
        if (playing !== it) stopVideo()
        if (it == null) { showSummary(); return }
        if (it.m.isVideo && playing !== it) startVideo(it)
        summary.visibility = View.GONE
        sortBox.visibility = View.VISIBLE
        // Image
        image.tag = it.m.id
        val cached = bitmaps.get(it.m.id)
        if (cached != null) image.setImageBitmap(cached) else { image.setImageDrawable(null); loadBitmap(it) }
        // Préchargement des suivantes
        items.drop(cur + 1).filter { x -> x.decision == 0 }.take(2).forEach { x -> if (bitmaps.get(x.m.id) == null) loadBitmap(x) }
        // Proposition automatique
        val people = it.faces.size
        badge.text = when {
            it.m.isVideo -> "▶ Vidéo" + if (it.m.durationMs > 0) " · " + duration(it.m.durationMs) else ""
            !it.done -> "Analyse…"
            people == 1 -> "👤 Personne détectée"
            people > 1 -> "👤 $people personnes détectées"
            it.auto == SKIP -> "🖼 Aucune personne détectée"
            else -> "Non analysée"
        }
        badge.background = GradientDrawable().apply {
            cornerRadius = dp(14f).toFloat()
            setColor(when {
                !it.done || it.m.isVideo -> Color.parseColor("#B3000000")
                people > 0 -> Color.parseColor("#E62E9E5B")
                it.auto == SKIP -> Color.parseColor("#E65B616E")
                else -> Color.parseColor("#B3000000")
            })
        }
        card.contentDescription = it.m.name + ". " + badge.text + ". Balaye à droite pour garder, à gauche pour écarter."
        chipBox.removeAllViews()
        chipBox.addView(chips(it) { showCurrent() })
    }

    private fun duration(ms: Long): String { val s = ms / 1000; return "%d:%02d".format(s / 60, s % 60) }

    // ---------- Lecture des vidéos ----------

    private fun startVideo(it: Item) {
        playing = it
        muteBtn.visibility = View.VISIBLE
        applyVolume()
        if (videoView.isAvailable) openPlayer(it) else {
            videoView.surfaceTextureListener = object : android.view.TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(st: android.graphics.SurfaceTexture, w: Int, h: Int) { playing?.let { p -> openPlayer(p) } }
                override fun onSurfaceTextureSizeChanged(st: android.graphics.SurfaceTexture, w: Int, h: Int) { fitVideo() }
                override fun onSurfaceTextureDestroyed(st: android.graphics.SurfaceTexture): Boolean { releasePlayer(); return true }
                override fun onSurfaceTextureUpdated(st: android.graphics.SurfaceTexture) {}
            }
        }
        videoView.alpha = 0f
        videoView.visibility = View.VISIBLE
    }

    private var videoW = 0
    private var videoH = 0

    private fun openPlayer(it: Item) {
        releasePlayer()
        val st = videoView.surfaceTexture ?: return
        lifecycleScope.launch {
            val size = withContext(Dispatchers.IO) { MediaRepo.videoSize(this@TriActivity, it.m.uri) }
            if (playing !== it) return@launch
            videoW = size?.first ?: 0; videoH = size?.second ?: 0
            try {
                val mp = android.media.MediaPlayer()
                player = mp
                mp.setSurface(android.view.Surface(st))
                mp.setDataSource(this@TriActivity, it.m.uri)
                mp.isLooping = true
                mp.setOnPreparedListener { p ->
                    if (player !== p) return@setOnPreparedListener
                    if (videoW == 0) { videoW = p.videoWidth; videoH = p.videoHeight }
                    applyVolume()
                    fitVideo()
                    p.start()
                    videoView.animate().alpha(1f).setDuration(150).start()
                }
                mp.setOnErrorListener { _, _, _ -> videoView.visibility = View.GONE; true }
                mp.prepareAsync()
            } catch (_: Exception) {
                videoView.visibility = View.GONE
            }
        }
    }

    /** Vidéo entière dans la carte, sans déformation. */
    private fun fitVideo() {
        val vw = videoView.width.toFloat(); val vh = videoView.height.toFloat()
        if (vw <= 0 || vh <= 0 || videoW <= 0 || videoH <= 0) return
        val s = minOf(vw / videoW, vh / videoH)
        val m = android.graphics.Matrix()
        m.setScale(videoW * s / vw, videoH * s / vh, vw / 2, vh / 2)
        videoView.setTransform(m)
    }

    private fun applyVolume() {
        val v = if (muted) 0f else 1f
        try { player?.setVolume(v, v) } catch (_: Exception) { }
        muteBtn.text = if (muted) "🔇 Son" else "🔊 Son"
        muteBtn.contentDescription = if (muted) "Activer le son" else "Couper le son"
    }

    private fun releasePlayer() {
        val p = player ?: return
        player = null
        try { p.stop() } catch (_: Exception) { }
        try { p.release() } catch (_: Exception) { }
    }

    private fun stopVideo() {
        playing = null
        releasePlayer()
        if (::videoView.isInitialized) { videoView.visibility = View.GONE; muteBtn.visibility = View.GONE }
    }

    override fun onPause() {
        super.onPause()
        stopVideo()
    }

    override fun onResume() {
        super.onResume()
        // Retour sur l'écran : la vidéo affichée repart
        items.getOrNull(cur)?.let { if (it.m.isVideo && playing == null && sortBox.visibility == View.VISIBLE) startVideo(it) }
    }

    private fun loadBitmap(it: Item) {
        lifecycleScope.launch {
            val b = withContext(Dispatchers.IO) { MediaRepo.decodeScaled(this@TriActivity, it.m.uri, 1440, it.m.isVideo) }
            if (b != null) {
                bitmaps.put(it.m.id, b)
                if (image.tag == it.m.id) image.setImageBitmap(b)
            }
        }
    }

    private fun showSummary() {
        sortBox.visibility = View.GONE
        summary.visibility = View.VISIBLE
        val kept = items.filter { it.decision == KEEP }
        val skipped = items.count { it.decision == SKIP }
        val names = kept.flatMap { k -> k.faces.filter { f -> f.on && f.sug != 0 }.map { f -> f.sug } + k.extra }
            .groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(6)
            .joinToString(", ") { "${tagName(it.key)} (${it.value})" }
        val lot = listOfNotNull(
            folders.firstOrNull { it.id == lotFolder }?.name?.let { "dossier « $it »" },
            tags.firstOrNull { it.id == lotTag }?.name?.let { "tag « $it »" })
        sumText.text = "Tri terminé.\n\n✓ ${kept.size} à envoyer\n✗ $skipped écartée(s)" +
            (if (names.isNotEmpty()) "\n\nTags : $names" else "") +
            (if (lot.isNotEmpty()) "\nPour tout l’envoi : " + lot.joinToString(" et ") else "")
        chkDelete.visibility = if (skipped > 0) View.VISIBLE else View.GONE
        btnSend.isEnabled = !sending
        btnSend.text = if (kept.isNotEmpty()) "Envoyer les ${kept.size}" else "Terminer"
    }

    /** Prénoms suggérés (cochés ✓ ou à confirmer ?), tags ajoutés à la main, et « + Tag ». */
    private fun chips(it: Item, onChange: () -> Unit): ChipGroup {
        val g = ChipGroup(this).apply { chipSpacingHorizontal = dp(6f); chipSpacingVertical = dp(4f) }
        fun chip(label: String, on: Boolean, maybe: Boolean, click: () -> Unit) = TextView(this).apply {
            text = label; textSize = 14f; typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
            setTextColor(color(if (on) R.color.on_blue else if (maybe) R.color.orange else R.color.text))
            background = GradientDrawable().apply {
                cornerRadius = dp(18f).toFloat()
                setColor(color(if (on) R.color.blue else R.color.surface2))
                if (!on) setStroke(dp(1f), color(if (maybe) R.color.orange else R.color.line))
            }
            minHeight = dp(36f)
            gravity = Gravity.CENTER
            setOnClickListener { click() }
        }
        it.faces.forEach { f ->
            if (f.sug == 0) return@forEach
            g.addView(chip(tagName(f.sug) + if (f.on) " ✓" else " ?", f.on, !f.on) { f.on = !f.on; onChange() })
        }
        it.extra.forEach { id -> g.addView(chip(tagName(id) + " ×", true, false) { it.extra.remove(id); onChange() }) }
        g.addView(chip("+ Tag", false, false) { pickTag { id -> addTag(it, id); onChange() } })
        return g
    }

    private fun addTag(it: Item, id: Int) {
        val f = it.faces.firstOrNull { f -> f.sug == id }
        if (f != null) f.on = true else it.extra.add(id)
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
                        showSummary()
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

    /** Enregistre les choix faits (les photos pas encore triées seront reproposées) puis lance l'envoi. */
    private fun commit() {
        if (sending) return
        sending = true
        analyzeJob?.cancel()
        btnSend.isEnabled = false
        btnSend.text = "Préparation…"
        val folderList = if (lotFolder != 0) listOf(lotFolder) else emptyList()
        if (lotFolder != 0) { Prefs.stickyFolderId = lotFolder; Prefs.stickyFolderName = folders.firstOrNull { it.id == lotFolder }?.name ?: "" }
        val skipped = ArrayList<MediaItem>()
        val deleteSkipped = chkDelete.isChecked && chkDelete.visibility == View.VISIBLE
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                for (it in items) {
                    when (it.decision) {
                        KEEP -> {
                            val t = LinkedHashSet<Int>()
                            if (lotTag != 0) t.add(lotTag)
                            t.addAll(it.extra)
                            it.faces.forEach { f -> if (f.on && f.sug != 0) t.add(f.sug) }
                            db.keep(it.m, t.toList(), folderList, facesJson(it))
                        }
                        SKIP -> { db.ignore(it.m.id); skipped.add(it.m) }
                    }
                }
            }
            if (deleteSkipped && skipped.isNotEmpty()) {
                try {
                    val pi = MediaStore.createDeleteRequest(contentResolver, skipped.map { it.uri })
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
        if (items.any { it.decision == KEEP }) startActivity(Intent(this, UploadActivity::class.java))
        finish()
    }

    private fun leave() {
        val decided = items.count { it.decision != 0 }
        if (decided == 0 || sending) { finish(); return }
        val kept = items.count { it.decision == KEEP }
        MaterialAlertDialogBuilder(this)
            .setTitle("Arrêter le tri ?")
            .setMessage("Tu as trié $decided photo(s) sur ${items.size}. Les autres te seront reproposées la prochaine fois.")
            .setPositiveButton(if (kept > 0) "Envoyer les $kept gardées" else "Enregistrer mon tri") { _, _ -> commit() }
            .setNeutralButton("Quitter sans enregistrer") { _, _ -> finish() }
            .setNegativeButton("Continuer", null)
            .show()
    }

    companion object {
        const val EXTRA_IDS = "ids"
        private const val KEEP = 1
        private const val SKIP = 2
    }
}
