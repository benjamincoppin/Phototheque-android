package fr.phototheque.app

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.LruCache
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.concurrent.Executors

/** Grille de toute la galerie du téléphone : on choisit autant de photos et vidéos que l'on veut. */
class PickActivity : AppCompatActivity() {

    private var items: List<MediaItem> = emptyList()
    private var sent: Set<Long> = emptySet()
    private val selected = LinkedHashSet<Long>()
    private val cache = LruCache<Long, Bitmap>(240)
    private val thumbs = Executors.newFixedThreadPool(4).asCoroutineDispatcher()
    private lateinit var adapter: Adapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_pick)
        val grid = findViewById<GridView>(R.id.grid)
        adapter = Adapter()
        grid.adapter = adapter
        grid.setOnItemClickListener { _, _, pos, _ -> toggle(items[pos].id); adapter.notifyDataSetChanged(); updateCount() }
        grid.setOnItemLongClickListener { _, _, pos, _ -> selectDay(items[pos]); true }
        findViewById<ImageButton>(R.id.btnBack).setOnClickListener { finish() }
        findViewById<TextView>(R.id.btnPeriod).setOnClickListener { choosePeriod() }
        findViewById<TextView>(R.id.btnClear).setOnClickListener { selected.clear(); adapter.notifyDataSetChanged(); updateCount() }
        findViewById<MaterialButton>(R.id.btnGo).setOnClickListener {
            // Ordre chronologique pour le tag, de la plus ancienne à la plus récente
            val ordered = items.filter { it.id in selected }.sortedBy { it.takenMs }.map { it.id }.toLongArray()
            startActivity(Intent(this, TriActivity::class.java).putExtra(TriActivity.EXTRA_IDS, ordered))
            finish()
        }
        updateCount()
        lifecycleScope.launch {
            val all = withContext(Dispatchers.IO) { MediaRepo.allItems(this@PickActivity) }
            sent = withContext(Dispatchers.IO) { LocalDb.get(this@PickActivity).sentIds() }
            items = all
            adapter.notifyDataSetChanged()
            val empty = findViewById<TextView>(R.id.empty)
            if (items.isEmpty()) {
                empty.text = if (MediaRepo.hasMediaAccess(this@PickActivity)) "Aucune photo sur le téléphone." else "L’appli n’a pas accès à tes photos (voir l’accueil)."
                empty.visibility = View.VISIBLE
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        thumbs.close()
    }

    private fun toggle(id: Long) {
        if (!selected.add(id)) selected.remove(id)
    }

    private fun dayKey(ms: Long): Int {
        val c = Calendar.getInstance()
        c.timeInMillis = ms
        return c.get(Calendar.YEAR) * 1000 + c.get(Calendar.DAY_OF_YEAR)
    }

    private fun selectDay(m: MediaItem) {
        val key = dayKey(m.takenMs)
        val day = items.filter { dayKey(it.takenMs) == key }.map { it.id }
        if (day.all { it in selected }) selected.removeAll(day.toSet()) else selected.addAll(day)
        adapter.notifyDataSetChanged()
        updateCount()
    }

    /** Sélection de toute une période (photos pas encore envoyées). */
    private fun choosePeriod() {
        val day = 86_400_000L
        val now = System.currentTimeMillis()
        val choices = listOf("7 derniers jours" to 7, "30 derniers jours" to 30, "3 derniers mois" to 92, "12 derniers mois" to 366, "Tout le téléphone" to 0)
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle("Sélectionner une période")
            .setItems(choices.map { it.first }.toTypedArray()) { _, which ->
                val days = choices[which].second
                val since = if (days == 0) 0L else now - days * day
                val ids = items.filter { it.takenMs >= since && it.id !in sent }.map { it.id }
                selected.addAll(ids)
                adapter.notifyDataSetChanged()
                updateCount()
                android.widget.Toast.makeText(this, "${ids.size} photo(s) et vidéo(s) pas encore envoyées sélectionnées.", android.widget.Toast.LENGTH_LONG).show()
            }
            .setNegativeButton("Annuler", null)
            .show()
    }

    private fun updateCount() {
        val n = selected.size
        findViewById<TextView>(R.id.count).text = if (n == 0) "Aucune sélection" else "$n sélectionné(s)"
        val go = findViewById<MaterialButton>(R.id.btnGo)
        go.isEnabled = n > 0
        go.text = if (n == 0) "Trier et envoyer" else "Trier et envoyer ($n)"
    }

    private fun dp(v: Float): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics).toInt()

    private class Holder(val image: ImageView, val check: TextView, val badge: TextView, val frame: FrameLayout) {
        var id: Long = -1
    }

    private inner class Adapter : BaseAdapter() {
        override fun getCount(): Int = items.size
        override fun getItem(position: Int): Any = items[position]
        override fun getItemId(position: Int): Long = items[position].id

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val holder: Holder
            val view: View
            if (convertView == null) {
                val size = (parent as GridView).columnWidth
                val frame = FrameLayout(this@PickActivity)
                frame.layoutParams = AbsListView.LayoutParams(AbsListView.LayoutParams.MATCH_PARENT, size)
                val img = ImageView(this@PickActivity).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    setBackgroundColor(Color.parseColor("#232731"))
                }
                frame.addView(img, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
                val check = TextView(this@PickActivity).apply {
                    gravity = Gravity.CENTER
                    setTextColor(Color.WHITE)
                    textSize = 14f
                }
                val lpc = FrameLayout.LayoutParams(dp(26f), dp(26f))
                lpc.gravity = Gravity.TOP or Gravity.END
                lpc.setMargins(dp(6f), dp(6f), dp(6f), dp(6f))
                frame.addView(check, lpc)
                val badge = TextView(this@PickActivity).apply {
                    setTextColor(Color.WHITE)
                    textSize = 11f
                    setPadding(dp(6f), dp(2f), dp(6f), dp(2f))
                    background = GradientDrawable().apply { cornerRadius = dp(6f).toFloat(); setColor(Color.parseColor("#B3000000")) }
                }
                val lpb = FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT)
                lpb.gravity = Gravity.BOTTOM or Gravity.START
                lpb.setMargins(dp(5f), dp(5f), dp(5f), dp(5f))
                frame.addView(badge, lpb)
                holder = Holder(img, check, badge, frame)
                frame.tag = holder
                view = frame
            } else {
                view = convertView
                holder = convertView.tag as Holder
            }
            val m = items[position]
            val isSel = m.id in selected
            holder.check.text = if (isSel) "✓" else ""
            holder.check.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (isSel) Color.parseColor("#4F8CFF") else Color.parseColor("#55000000"))
                setStroke(dp(2f), Color.WHITE)
            }
            holder.frame.foreground = if (isSel) GradientDrawable().apply { setStroke(dp(4f), Color.parseColor("#4F8CFF")) } else null
            holder.image.alpha = if (isSel) 0.8f else 1f
            val badge = when {
                m.id in sent -> "envoyée ✓"
                m.isVideo -> "▶ vidéo"
                else -> ""
            }
            holder.badge.text = badge
            holder.badge.visibility = if (badge.isEmpty()) View.GONE else View.VISIBLE

            if (holder.id != m.id) {
                holder.id = m.id
                val cached = cache.get(m.id)
                holder.image.setImageBitmap(cached)
                if (cached == null) {
                    val want = m.id
                    lifecycleScope.launch {
                        val bmp = withContext(thumbs) { if (holder.id == want) MediaRepo.thumbnail(this@PickActivity, m.uri, 256) else null }
                        if (bmp != null) {
                            cache.put(want, bmp)
                            if (holder.id == want) holder.image.setImageBitmap(bmp)
                        }
                    }
                }
            }
            return view
        }
    }
}
