package fr.phototheque.app

import android.Manifest
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var selection: SelectionBar

    private val askPerms = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refresh() }

    private lateinit var header: View
    private lateinit var adapter: LibraryAdapter

    // Filtres de la photothèque
    private var sortAdded = true
    private var year = 0
    private var month = 0
    private var kind = ""
    private val tagIds = LinkedHashSet<Int>()
    private var folderId = 0
    private var placeId = 0
    private var placeName = ""
    private var meta = Meta(emptyList(), emptyList())

    private var page = 0
    private var hasMore = true
    private var loading = false
    private var generation = 0
    private var lastLoad = 0L

    private fun <T : View> h(id: Int): T = header.findViewById(id)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!Prefs.isLoggedIn) {
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
            return
        }
        setContentView(R.layout.activity_main)
        val list = findViewById<RecyclerView>(R.id.list)
        val widthDp = resources.displayMetrics.widthPixels / resources.displayMetrics.density
        val span = maxOf(3, (widthDp / 120).toInt())
        val glm = GridLayoutManager(this, span)
        glm.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int): Int = if (position == 0) span else 1
        }
        // Le gestionnaire de grille doit exister avant de créer l'en-tête
        list.layoutManager = glm
        header = layoutInflater.inflate(R.layout.main_header, list, false)
        adapter = LibraryAdapter(header, { item -> openItem(item) }, { item ->
            MediaActions(this).show(item) { removed -> if (removed) reloadLibrary() }
        })
        list.adapter = adapter
        selection = SelectionBar(this, adapter) { reloadLibrary(); loadAlbums() }
        h<MaterialButton>(R.id.btnSelect).setOnClickListener { if (selection.active) selection.stop() else selection.start() }
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (selection.active) selection.stop()
                else { isEnabled = false; onBackPressedDispatcher.onBackPressed() }
            }
        })
        list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                if (glm.findLastVisibleItemPosition() >= adapter.itemCount - 30) loadMore()
            }
        })

        h<ImageButton>(R.id.btnSettings).setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        h<MaterialButton>(R.id.btnSort).setOnClickListener { startActivity(Intent(this, TriActivity::class.java)) }
        h<MaterialButton>(R.id.btnPick).setOnClickListener { startActivity(Intent(this, PickActivity::class.java)) }
        h<MaterialButton>(R.id.btnResume).setOnClickListener { startActivity(Intent(this, UploadActivity::class.java)) }
        h<MaterialButton>(R.id.btnAlbums).setOnClickListener { startActivity(Intent(this, AlbumsActivity::class.java)) }
        h<MaterialButton>(R.id.btnGallery).setOnClickListener { startActivity(Intent(this, GalleryActivity::class.java)) }
        h<MaterialButton>(R.id.btnMap).setOnClickListener { startActivity(Intent(this, GalleryActivity::class.java).putExtra("next", "/map")) }
        h<TextView>(R.id.permWarning).setOnClickListener { requestPerms() }
        h<TextView>(R.id.server).text = Prefs.serverUrl
        setupFilters()

        if (!MediaRepo.hasMediaAccess(this)) requestPerms()
        Reminder.schedule(this)
        if (Prefs.autoUpdate && AppUpdater.shouldAutoCheck(this)) {
            val flow = UpdateFlow(this)
            flow.checkAndPropose(true) { info ->
                val b = h<MaterialButton>(R.id.btnUpdate)
                if (info != null) {
                    b.text = "Mise à jour disponible (${info.label}) : installer"
                    b.visibility = View.VISIBLE
                    b.setOnClickListener { flow.start(info) }
                }
            }
        }
        lifecycleScope.launch {
            try { meta = Api.meta() } catch (_: Exception) { }
        }
    }

    private fun requestPerms() {
        askPerms.launch(MediaRepo.mediaPermissions() + Manifest.permission.POST_NOTIFICATIONS)
    }

    override fun onResume() {
        super.onResume()
        if (Prefs.isLoggedIn && ::header.isInitialized) {
            refresh()
            // Ne recharge la grille que si nécessaire, pour garder la position de défilement
            if (adapter.items.isEmpty() || LibraryState.changed || System.currentTimeMillis() - lastLoad > 60_000) { reloadLibrary(); loadAlbums() }
            LibraryState.changed = false
        }
    }

    // ---------- Albums (personnes, dossiers, tags) ----------

    private fun loadAlbums() {
        val strip = h<LinearLayout>(R.id.albumStrip)
        val empty = h<TextView>(R.id.albumEmpty)
        lifecycleScope.launch {
            val all = try { Api.albums() } catch (_: Exception) { return@launch }
            strip.removeAllViews()
            val ordered = AlbumUi.sections(all).flatMap { it.second }
            empty.visibility = if (ordered.isEmpty()) View.VISIBLE else View.GONE
            empty.text = "Aucun album pour l’instant. Ajoute des tags ou des dossiers à tes photos (appui long sur une photo)."
            val w = AlbumUi.dp(this@MainActivity, 104f)
            val gap = AlbumUi.dp(this@MainActivity, 10f)
            for (a in ordered.take(15)) {
                val card = AlbumUi.card(this@MainActivity, a, w) { AlbumUi.open(this@MainActivity, it) }
                strip.addView(card, LinearLayout.LayoutParams(w, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = gap })
            }
            if (ordered.size > 15) {
                val more = MaterialButton(this@MainActivity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                    text = "Tous les albums (${ordered.size})"
                    setOnClickListener { startActivity(Intent(this@MainActivity, AlbumsActivity::class.java)) }
                }
                strip.addView(more, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, w).apply { gravity = android.view.Gravity.TOP })
            }
        }
    }

    // ---------- Photothèque ----------

    /** Toucher = consulter en plein écran (glisser pour passer d'une photo à l'autre). */
    private fun openItem(item: LibItem) {
        LibraryState.items = adapter.items.toList()
        LibraryState.changed = false
        startActivity(Intent(this, ViewerActivity::class.java).putExtra(ViewerActivity.EXTRA_INDEX, adapter.items.indexOf(item)))
    }

    private fun params(): Map<String, String> = mapOf(
        "sort" to if (sortAdded) "added" else "",
        "y" to if (year > 0) year.toString() else "",
        "m" to if (month > 0) month.toString() else "",
        "kind" to kind,
        "tags" to tagIds.joinToString(","),
        "folder" to if (folderId > 0) folderId.toString() else "",
        "place" to if (placeId > 0) placeId.toString() else "",
    )

    private fun reloadLibrary() {
        lastLoad = System.currentTimeMillis()
        generation++
        page = 0
        hasMore = true
        loading = false
        adapter.items.clear()
        adapter.notifyDataSetChanged()
        updateFilterChips()
        loadMore()
    }

    private fun loadMore() {
        if (loading || !hasMore) return
        loading = true
        val gen = generation
        val next = page + 1
        val info = h<TextView>(R.id.libInfo)
        if (next == 1) info.text = "Chargement…"
        lifecycleScope.launch {
            try {
                val j = Api.media(params(), next)
                if (gen != generation) return@launch
                val arr = j.getJSONArray("items")
                val start = adapter.items.size
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    adapter.items.add(
                        LibItem(o.getInt("id"), o.getString("kind"), o.getString("taken_at"), o.getString("uploaded_at"),
                            if (o.isNull("duration")) null else o.getLong("duration"))
                    )
                }
                adapter.notifyItemRangeInserted(start + 1, arr.length())
                page = next
                hasMore = j.optBoolean("has_more", false)
                val total = j.optInt("total", adapter.items.size)
                info.text = when (total) {
                    0 -> "Aucune photo pour ces filtres."
                    1 -> "1 élément"
                    else -> "$total éléments"
                } + if (total > 0) (if (sortAdded) " · les derniers ajoutés en premier" else " · les plus récents en premier") else ""
            } catch (e: Exception) {
                if (gen == generation) info.text = "Photothèque indisponible : " + (e.message ?: "hors ligne")
            } finally {
                if (gen == generation) loading = false
            }
        }
    }

    private fun setupFilters() {
        h<ChipGroup>(R.id.sortGroup).setOnCheckedStateChangeListener { _, ids ->
            val added = ids.contains(R.id.chipAdded)
            if (added != sortAdded) { sortAdded = added; reloadLibrary() }
        }
        h<Chip>(R.id.chipPeriod).setOnClickListener { choosePeriod() }
        h<Chip>(R.id.chipKind).setOnClickListener {
            val labels = arrayOf("Photos et vidéos", "Photos", "Vidéos")
            val values = arrayOf("", "photo", "video")
            MaterialAlertDialogBuilder(this).setTitle("Type")
                .setSingleChoiceItems(labels, values.indexOf(kind)) { d, w -> kind = values[w]; d.dismiss(); reloadLibrary() }
                .show()
        }
        h<Chip>(R.id.chipTags).setOnClickListener { chooseTags() }
        h<Chip>(R.id.chipFolder).setOnClickListener { chooseFolder() }
        h<Chip>(R.id.chipPlace).setOnClickListener { choosePlace() }
        h<Chip>(R.id.chipReset).setOnClickListener {
            year = 0; month = 0; kind = ""; tagIds.clear(); folderId = 0; placeId = 0; placeName = ""
            reloadLibrary()
        }
    }

    private fun updateFilterChips() {
        val months = arrayOf("", "janvier", "février", "mars", "avril", "mai", "juin", "juillet", "août", "septembre", "octobre", "novembre", "décembre")
        h<Chip>(R.id.chipPeriod).text = when {
            year > 0 && month > 0 -> "Période : ${months[month]} $year"
            year > 0 -> "Période : $year"
            else -> "Période : toutes"
        }
        h<Chip>(R.id.chipKind).text = when (kind) { "photo" -> "Photos"; "video" -> "Vidéos"; else -> "Photos et vidéos" }
        h<Chip>(R.id.chipTags).text = when (tagIds.size) {
            0 -> "Tags"
            1 -> "Tag : " + (meta.tags.firstOrNull { it.id == tagIds.first() }?.name ?: "1")
            else -> "Tags : ${tagIds.size}"
        }
        h<Chip>(R.id.chipFolder).text = if (folderId > 0) "Dossier : " + (meta.folders.firstOrNull { it.id == folderId }?.name ?: "") else "Dossier"
        h<Chip>(R.id.chipPlace).text = if (placeId > 0) "Lieu : $placeName" else "Lieu"
        h<Chip>(R.id.chipReset).visibility = if (year > 0 || kind.isNotEmpty() || tagIds.isNotEmpty() || folderId > 0 || placeId > 0) View.VISIBLE else View.GONE
    }

    private fun choosePeriod() {
        lifecycleScope.launch {
            try {
                val years = Api.timeline().getJSONArray("years")
                val labels = ArrayList<String>()
                val values = ArrayList<Pair<Int, Int>>()
                labels.add("Toutes les dates"); values.add(0 to 0)
                for (i in 0 until years.length()) {
                    val y = years.getJSONObject(i)
                    labels.add("${y.getInt("y")}  (${y.getInt("n")})"); values.add(y.getInt("y") to 0)
                    val ms = y.getJSONArray("months")
                    for (k in 0 until ms.length()) {
                        val mo = ms.getJSONObject(k)
                        labels.add("      ${mo.getString("name")} ${y.getInt("y")}  (${mo.getInt("n")})")
                        values.add(y.getInt("y") to mo.getInt("m"))
                    }
                }
                MaterialAlertDialogBuilder(this@MainActivity).setTitle("Date de la photo")
                    .setSingleChoiceItems(labels.toTypedArray(), values.indexOf(year to month).coerceAtLeast(0)) { d, w ->
                        year = values[w].first; month = values[w].second
                        d.dismiss()
                        reloadLibrary()
                    }
                    .show()
            } catch (e: Exception) {
                android.widget.Toast.makeText(this@MainActivity, "Serveur injoignable.", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun chooseTags() {
        lifecycleScope.launch {
            try { meta = Api.meta() } catch (_: Exception) { }
            if (meta.tags.isEmpty()) {
                android.widget.Toast.makeText(this@MainActivity, "Aucun tag pour l’instant.", android.widget.Toast.LENGTH_SHORT).show()
                return@launch
            }
            val names = meta.tags.map { it.name }.toTypedArray()
            val checked = meta.tags.map { it.id in tagIds }.toBooleanArray()
            MaterialAlertDialogBuilder(this@MainActivity).setTitle("Photos avec…")
                .setMultiChoiceItems(names, checked) { _, w, on -> checked[w] = on }
                .setNegativeButton("Annuler", null)
                .setPositiveButton("Filtrer") { _, _ ->
                    tagIds.clear()
                    meta.tags.forEachIndexed { i, t -> if (checked[i]) tagIds.add(t.id) }
                    reloadLibrary()
                }
                .show()
        }
    }

    private fun choosePlace() {
        lifecycleScope.launch {
            val places = try { Api.places() } catch (e: Exception) {
                android.widget.Toast.makeText(this@MainActivity, "Serveur injoignable.", android.widget.Toast.LENGTH_SHORT).show()
                return@launch
            }
            if (places.isEmpty()) {
                android.widget.Toast.makeText(this@MainActivity, "Aucun lieu pour l’instant (ouvre la carte pour lancer l’analyse).", android.widget.Toast.LENGTH_LONG).show()
                return@launch
            }
            val names = arrayOf("Tous les lieux") + places.map { it.name }.toTypedArray()
            val current = places.indexOfFirst { it.id == placeId } + 1
            MaterialAlertDialogBuilder(this@MainActivity).setTitle("Lieu")
                .setSingleChoiceItems(names, current) { d, w ->
                    if (w == 0) { placeId = 0; placeName = "" } else { placeId = places[w - 1].id; placeName = places[w - 1].name.substringBeforeLast(" (") }
                    d.dismiss()
                    reloadLibrary()
                }
                .show()
        }
    }

    private fun chooseFolder() {
        lifecycleScope.launch {
            try { meta = Api.meta() } catch (_: Exception) { }
            val names = arrayOf("Tous") + meta.folders.map { it.name }.toTypedArray()
            val current = meta.folders.indexOfFirst { it.id == folderId } + 1
            MaterialAlertDialogBuilder(this@MainActivity).setTitle("Dossier")
                .setSingleChoiceItems(names, current) { d, w ->
                    folderId = if (w == 0) 0 else meta.folders[w - 1].id
                    d.dismiss()
                    reloadLibrary()
                }
                .show()
        }
    }

    // ---------- En-tête ----------

    private fun refresh() {
        val today = SimpleDateFormat("EEEE d MMMM", Locale.FRANCE).format(Date())
        h<TextView>(R.id.today).text = today.replaceFirstChar { it.uppercase() }
        h<TextView>(R.id.reminderLine).text =
            if (Prefs.reminderOn) String.format(Locale.FRANCE, "Rappel chaque soir à %02d:%02d", Prefs.reminderHour, Prefs.reminderMinute) else "Rappel désactivé"
        val warn = h<TextView>(R.id.permWarning)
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
            h<TextView>(R.id.newCount).text = when (items.size) {
                0 -> "Rien de nouveau à trier"
                1 -> "1 nouvel élément à trier"
                else -> "${items.size} nouveaux éléments à trier"
            }
            h<TextView>(R.id.newDetail).text =
                if (items.isEmpty()) "Tout est à jour." else "$photos photo${if (photos > 1) "s" else ""} · $videos vidéo${if (videos > 1) "s" else ""}"
            h<MaterialButton>(R.id.btnSort).isEnabled = items.isNotEmpty()
            h<TextView>(R.id.queueCount).text = queue.toString()
            val resume = h<MaterialButton>(R.id.btnResume)
            resume.visibility = if (queue > 0) View.VISIBLE else View.GONE
            resume.text = "Envoyer les $queue élément(s) en attente"
            try {
                h<TextView>(R.id.monthCount).text = Api.monthCount().toString()
            } catch (e: ApiException) {
                if (e.code == 401) {
                    Prefs.logout()
                    startActivity(Intent(this@MainActivity, LoginActivity::class.java))
                    finish()
                }
            } catch (_: Exception) {
                h<TextView>(R.id.monthCount).text = "hors ligne"
            }
        }
    }
}
