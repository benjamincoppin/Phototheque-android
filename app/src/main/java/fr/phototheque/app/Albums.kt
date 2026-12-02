package fr.phototheque.app

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.imageview.ShapeableImageView
import com.google.android.material.shape.ShapeAppearanceModel
import kotlinx.coroutines.launch

/** Construction des cartes d'album (couverture, nom, nombre de photos). */
object AlbumUi {
    fun dp(ctx: Context, v: Float): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, ctx.resources.displayMetrics).toInt()

    fun label(a: Album): String = when {
        a.count < 0 -> ""
        a.count == 0 -> "vide"
        a.kind == "untagged" -> if (a.count == 1) "1 photo sans tag" else "${a.count} photos sans tag"
        a.count == 1 -> "1 élément"
        else -> "${a.count} éléments"
    }

    /** Carte d'album ; [width] en pixels (la couverture est carrée). */
    fun card(ctx: Context, a: Album, width: Int, onClick: (Album) -> Unit): View {
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT)
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick(a) }
            contentDescription = (if (a.isFolder) "Dossier " else "Album ") + a.name + ", " + label(a)
        }
        val radius = dp(ctx, 14f).toFloat()
        val cover = FrameLayout(ctx)
        val img = ShapeableImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            shapeAppearanceModel = ShapeAppearanceModel.builder().setAllCornerSizes(radius).build()
            background = GradientDrawable().apply { cornerRadius = radius; setColor(ContextCompat.getColor(ctx, R.color.surface2)) }
        }
        cover.addView(img, FrameLayout.LayoutParams(width, width))
        if (a.cover != null) {
            ThumbLoader.load(a.cover, img)
        } else {
            // Pas encore de photo : initiale (personne) ou icône dossier, sur la couleur du tag
            val tint = try { if (a.color.isNotEmpty()) Color.parseColor(a.color) else ContextCompat.getColor(ctx, R.color.blue) } catch (_: Exception) { ContextCompat.getColor(ctx, R.color.blue) }
            img.background = GradientDrawable().apply { cornerRadius = radius; setColor(Color.argb(70, Color.red(tint), Color.green(tint), Color.blue(tint))) }
            if (a.isFolder) {
                val ic = ImageView(ctx).apply { setImageResource(R.drawable.ic_folder); setColorFilter(tint) }
                cover.addView(ic, FrameLayout.LayoutParams(width / 3, width / 3, Gravity.CENTER))
            } else {
                val t = TextView(ctx).apply {
                    text = a.name.trim().take(1).uppercase()
                    setTextColor(tint); textSize = 34f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
                }
                cover.addView(t, FrameLayout.LayoutParams(width, width))
            }
        }
        if (a.kind == "untagged") {
            val b = TextView(ctx).apply {
                text = "🏷 À taguer"
                setTextColor(Color.WHITE); textSize = 11f; typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(ctx, 7f), dp(ctx, 2f), dp(ctx, 7f), dp(ctx, 2f))
                background = GradientDrawable().apply { cornerRadius = dp(ctx, 8f).toFloat(); setColor(Color.parseColor("#E6FF8A3D")) }
            }
            cover.addView(b, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply { setMargins(dp(ctx, 6f), dp(ctx, 6f), 0, 0) })
        }
        if (a.isFolder && a.cover != null) {
            // Petit badge « dossier » pour les distinguer des personnes
            val b = ImageView(ctx).apply {
                setImageResource(R.drawable.ic_folder)
                setColorFilter(Color.WHITE)
                val p = dp(ctx, 4f); setPadding(p, p, p, p)
                background = GradientDrawable().apply { cornerRadius = dp(ctx, 8f).toFloat(); setColor(Color.parseColor("#99000000")) }
            }
            val s = dp(ctx, 26f)
            cover.addView(b, FrameLayout.LayoutParams(s, s, Gravity.TOP or Gravity.START).apply { setMargins(dp(ctx, 6f), dp(ctx, 6f), 0, 0) })
        }
        box.addView(cover)
        box.addView(TextView(ctx).apply {
            text = a.name
            setTextColor(ContextCompat.getColor(ctx, R.color.text)); textSize = 14f; typeface = Typeface.DEFAULT_BOLD
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(ctx, 2f), dp(ctx, 6f), dp(ctx, 2f), 0)
        })
        val l = label(a)
        if (l.isNotEmpty()) box.addView(TextView(ctx).apply {
            text = l
            setTextColor(ContextCompat.getColor(ctx, R.color.muted)); textSize = 12f
            setPadding(dp(ctx, 2f), 0, dp(ctx, 2f), 0)
        })
        return box
    }

    fun open(ctx: Context, a: Album) {
        ctx.startActivity(Intent(ctx, AlbumActivity::class.java)
            .putExtra(AlbumActivity.EXTRA_ID, a.id)
            .putExtra(AlbumActivity.EXTRA_FOLDER, a.isFolder)
            .putExtra(AlbumActivity.EXTRA_UNTAGGED, a.kind == "untagged")
            .putExtra(AlbumActivity.EXTRA_NAME, a.name))
    }

    /** Ordre d'affichage : à taguer, personnes, puis dossiers, puis autres tags. */
    fun sections(all: List<Album>): List<Pair<String, List<Album>>> = listOf(
        "À faire" to all.filter { it.kind == "untagged" && it.count != 0 },
        "Personnes" to all.filter { !it.isFolder && it.kind == "person" },
        "Dossiers" to all.filter { it.isFolder },
        "Autres tags" to all.filter { !it.isFolder && it.kind != "person" && it.kind != "untagged" },
    ).filter { it.second.isNotEmpty() }
}

/** Tous les albums : personnes, dossiers et autres tags. */
class AlbumsActivity : AppCompatActivity() {

    private lateinit var list: RecyclerView
    private lateinit var info: TextView
    private val rows = ArrayList<Any>() // String = titre de section, Album = carte
    private var span = 3

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = AlbumUi.dp(this, 16f)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            setBackgroundColor(ContextCompat.getColor(this@AlbumsActivity, R.color.bg))
        }
        root.addView(topBar("Albums") { finish() })
        info = TextView(this).apply {
            setTextColor(ContextCompat.getColor(this@AlbumsActivity, R.color.muted))
            setPadding(pad, 0, pad, AlbumUi.dp(this@AlbumsActivity, 4f))
            text = "Chargement…"
        }
        root.addView(info)
        list = RecyclerView(this).apply { clipToPadding = false; setPadding(pad - AlbumUi.dp(this@AlbumsActivity, 6f), 0, pad - AlbumUi.dp(this@AlbumsActivity, 6f), pad * 2) }
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        val widthDp = resources.displayMetrics.widthPixels / resources.displayMetrics.density
        span = maxOf(2, ((widthDp - 20) / 120).toInt())
        val glm = GridLayoutManager(this, span)
        glm.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int): Int = if (rows[position] is String) span else 1
        }
        list.layoutManager = glm
        list.adapter = Adapter()
    }

    override fun onResume() {
        super.onResume()
        load()
    }

    private fun load() {
        lifecycleScope.launch {
            try {
                val all = Api.albums()
                rows.clear()
                for ((title, items) in AlbumUi.sections(all)) { rows.add(title); rows.addAll(items) }
                info.text = if (all.isEmpty())
                    "Aucun album pour l’instant. Ajoute des tags ou des dossiers à tes photos (appui long sur une photo de l’accueil)."
                else "Personnes, dossiers et tags de la photothèque commune."
                list.adapter?.notifyDataSetChanged()
            } catch (e: Exception) {
                info.text = "Albums indisponibles : " + (e.message ?: "hors ligne")
            }
        }
    }

    private inner class Adapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = rows.size
        override fun getItemViewType(position: Int) = if (rows[position] is String) 0 else 1
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val ctx = parent.context
            val v: View = if (viewType == 0) TextView(ctx).apply {
                setTextColor(ContextCompat.getColor(ctx, R.color.text)); textSize = 18f; typeface = Typeface.DEFAULT_BOLD
                setPadding(AlbumUi.dp(ctx, 6f), AlbumUi.dp(ctx, 18f), 0, AlbumUi.dp(ctx, 8f))
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            } else FrameLayout(ctx).apply {
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                val p = AlbumUi.dp(ctx, 6f); setPadding(p, p, p, p)
            }
            return object : RecyclerView.ViewHolder(v) {}
        }
        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val r = rows[position]
            if (r is String) { (holder.itemView as TextView).text = r; return }
            val frame = holder.itemView as FrameLayout
            frame.removeAllViews()
            val w = list.width - list.paddingLeft - list.paddingRight
            val cell = (if (w > 0) w else resources.displayMetrics.widthPixels) / span - AlbumUi.dp(this@AlbumsActivity, 12f)
            frame.addView(AlbumUi.card(this@AlbumsActivity, r as Album, cell) { AlbumUi.open(this@AlbumsActivity, it) })
        }
    }
}

/** Barre du haut commune : bouton retour + titre. */
fun AppCompatActivity.topBar(title: String, onBack: () -> Unit): View {
    val bar = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val p = AlbumUi.dp(this@topBar, 16f)
        setPadding(p, p, p, AlbumUi.dp(this@topBar, 8f))
    }
    val s = AlbumUi.dp(this, 48f)
    bar.addView(ImageButton(this).apply {
        setImageResource(R.drawable.ic_back)
        setBackgroundResource(R.drawable.bg_circle_plain)
        contentDescription = "Retour"
        setOnClickListener { onBack() }
    }, LinearLayout.LayoutParams(s, s))
    bar.addView(TextView(this).apply {
        text = title
        setTextColor(ContextCompat.getColor(this@topBar, R.color.text)); textSize = 24f; typeface = Typeface.DEFAULT_BOLD
        maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
        setPadding(AlbumUi.dp(this@topBar, 12f), 0, 0, 0)
    }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    return bar
}

/** Les photos d'un dossier ou d'un tag. */
class AlbumActivity : AppCompatActivity() {

    private lateinit var adapter: LibraryAdapter
    private lateinit var info: TextView
    private var albumId = 0
    private var isFolder = false
    private var untagged = false
    private lateinit var selection: SelectionBar
    private var page = 0
    private var hasMore = true
    private var loading = false
    private var generation = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        albumId = intent.getIntExtra(EXTRA_ID, 0)
        isFolder = intent.getBooleanExtra(EXTRA_FOLDER, false)
        untagged = intent.getBooleanExtra(EXTRA_UNTAGGED, false)
        val name = intent.getStringExtra(EXTRA_NAME) ?: ""

        val root = FrameLayout(this).apply {
            fitsSystemWindows = true
            setBackgroundColor(ContextCompat.getColor(this@AlbumActivity, R.color.bg))
        }
        val list = RecyclerView(this).apply { clipToPadding = false; setPadding(0, 0, 0, AlbumUi.dp(this@AlbumActivity, 24f)) }
        root.addView(list, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(root)

        val header = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        header.addView(topBar(name) { finish() })
        info = TextView(this).apply {
            setTextColor(ContextCompat.getColor(this@AlbumActivity, R.color.muted))
            val p = AlbumUi.dp(this@AlbumActivity, 20f)
            setPadding(p, 0, p, AlbumUi.dp(this@AlbumActivity, 10f))
            text = "Chargement…"
        }
        header.addView(info)
        val selBtn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply { text = "Sélectionner" }
        header.addView(selBtn, LinearLayout.LayoutParams(-2, -2).apply { setMargins(AlbumUi.dp(this@AlbumActivity, 16f), 0, 0, AlbumUi.dp(this@AlbumActivity, 10f)) })

        val widthDp = resources.displayMetrics.widthPixels / resources.displayMetrics.density
        val span = maxOf(3, (widthDp / 120).toInt())
        val glm = GridLayoutManager(this, span)
        glm.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int): Int = if (position == 0) span else 1
        }
        list.layoutManager = glm
        header.layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        adapter = LibraryAdapter(header, { item ->
            LibraryState.items = adapter.items.toList()
            LibraryState.changed = false
            startActivity(Intent(this, ViewerActivity::class.java).putExtra(ViewerActivity.EXTRA_INDEX, adapter.items.indexOf(item)))
        }, { item ->
            MediaActions(this).show(item) { changed -> if (changed) reload() }
        })
        list.adapter = adapter
        list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                if (glm.findLastVisibleItemPosition() >= adapter.itemCount - 30) loadMore()
            }
        })
        selection = SelectionBar(this, adapter) { reload() }
        selBtn.setOnClickListener { if (selection.active) selection.stop() else selection.start() }
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { if (selection.active) selection.stop() else finish() }
        })
        reload()
    }

    override fun onResume() {
        super.onResume()
        // Retour de la visionneuse après une modification (tag retiré, photo à la corbeille…)
        if (LibraryState.changed && page > 0) { LibraryState.changed = false; reload() }
    }

    private fun reload() {
        generation++
        page = 0; hasMore = true; loading = false
        adapter.items.clear()
        adapter.notifyDataSetChanged()
        loadMore()
    }

    private fun loadMore() {
        if (loading || !hasMore) return
        loading = true
        val gen = generation
        val next = page + 1
        val params = when {
            untagged -> mapOf("notag" to "1")
            isFolder -> mapOf("folder" to albumId.toString())
            else -> mapOf("tags" to albumId.toString())
        }
        lifecycleScope.launch {
            try {
                val j = Api.media(params, next)
                if (gen != generation) return@launch
                val arr = j.getJSONArray("items")
                val start = adapter.items.size
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    adapter.items.add(LibItem(o.getInt("id"), o.getString("kind"), o.getString("taken_at"), o.getString("uploaded_at"),
                        if (o.isNull("duration")) null else o.getLong("duration")))
                }
                adapter.notifyItemRangeInserted(start + 1, arr.length())
                page = next
                hasMore = j.optBoolean("has_more", false)
                val total = j.optInt("total", adapter.items.size)
                info.text = when (total) {
                    0 -> if (untagged) "Bravo : toutes les photos ont au moins un tag." else if (isFolder) "Ce dossier est vide." else "Aucune photo avec ce tag."
                    1 -> "1 élément"
                    else -> "$total éléments · les plus récents en premier"
                } + if (untagged && total > 0) "\nTouche « Sélectionner », coche les photos, puis « + Tags »." else ""
            } catch (e: Exception) {
                if (gen == generation) info.text = "Album indisponible : " + (e.message ?: "hors ligne")
            } finally {
                if (gen == generation) loading = false
            }
        }
    }

    companion object {
        const val EXTRA_ID = "album_id"
        const val EXTRA_FOLDER = "album_folder"
        const val EXTRA_NAME = "album_name"
        const val EXTRA_UNTAGGED = "album_untagged"
    }
}
