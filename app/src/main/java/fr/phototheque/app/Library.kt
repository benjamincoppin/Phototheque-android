package fr.phototheque.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.util.LruCache
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import java.util.concurrent.Executors

data class LibItem(val id: Int, val kind: String, val takenAt: String, val uploadedAt: String, val durationMs: Long?)

/** Liste affichée sur l'accueil, partagée avec la visionneuse. */
object LibraryState {
    var items: List<LibItem> = emptyList()
    var changed = false
}

/** Case carrée de la grille. */
class SquareFrame @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : FrameLayout(ctx, attrs) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, widthMeasureSpec)
    }
}

/** Chargement des miniatures du serveur, avec cache mémoire. */
object ThumbLoader {
    private val cache = object : LruCache<Int, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: Int, value: Bitmap): Int = value.byteCount
    }
    private val pool = Executors.newFixedThreadPool(4)
    private val main = Handler(Looper.getMainLooper())

    fun clear() = cache.evictAll()

    fun load(id: Int, view: ImageView) {
        view.tag = id
        val hit = cache.get(id)
        if (hit != null) { view.setImageBitmap(hit); return }
        view.setImageDrawable(null)
        pool.execute {
            if (view.tag != id) return@execute
            val bmp = try {
                Api.thumbBytes(id)?.let { b ->
                    val o = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }
                    BitmapFactory.decodeByteArray(b, 0, b.size, o)
                }
            } catch (e: Exception) { null }
            if (bmp != null) {
                cache.put(id, bmp)
                main.post { if (view.tag == id) view.setImageBitmap(bmp) }
            }
        }
    }
}

/** Accueil : en-tête (boutons, filtres) puis la grille des photos du serveur. */
class LibraryAdapter(private val header: View, private val onOpen: (LibItem) -> Unit, private val onLong: (LibItem) -> Unit) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    val items = ArrayList<LibItem>()

    /** Sélection multiple : quand elle est active, toucher une photo la coche au lieu de l'ouvrir. */
    val selected = LinkedHashSet<Int>()
    var selecting = false
        set(v) { field = v; if (!v) selected.clear(); notifyItemRangeChanged(1, items.size) }
    var onSelection: (() -> Unit)? = null

    fun toggle(id: Int) {
        if (!selected.add(id)) selected.remove(id)
        val i = items.indexOfFirst { it.id == id }
        if (i >= 0) notifyItemChanged(i + 1)
        onSelection?.invoke()
    }

    fun selectAll() {
        val all = items.all { it.id in selected }
        if (all) selected.clear() else items.forEach { selected.add(it.id) }
        notifyItemRangeChanged(1, items.size)
        onSelection?.invoke()
    }

    private class HeaderHolder(v: View) : RecyclerView.ViewHolder(v)
    private class ThumbHolder(v: View, val image: ImageView, val badge: TextView, val check: TextView) : RecyclerView.ViewHolder(v)

    override fun getItemCount(): Int = items.size + 1
    override fun getItemViewType(position: Int): Int = if (position == 0) 0 else 1

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        if (viewType == 0) {
            (header.parent as? ViewGroup)?.removeView(header)
            return HeaderHolder(header)
        }
        val ctx = parent.context
        val dp = { v: Float -> TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, ctx.resources.displayMetrics).toInt() }
        val frame = SquareFrame(ctx)
        val lp = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.setMargins(dp(1.5f), dp(1.5f), dp(1.5f), dp(1.5f))
        frame.layoutParams = lp
        val img = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(Color.parseColor("#232731"))
        }
        frame.addView(img, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        val badge = TextView(ctx).apply {
            setTextColor(Color.WHITE)
            textSize = 11f
            setPadding(dp(6f), dp(2f), dp(6f), dp(2f))
            background = GradientDrawable().apply { cornerRadius = dp(6f).toFloat(); setColor(Color.parseColor("#B3000000")) }
        }
        val blp = FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT)
        blp.gravity = Gravity.BOTTOM or Gravity.END
        blp.setMargins(dp(5f), dp(5f), dp(5f), dp(5f))
        frame.addView(badge, blp)
        val check = TextView(ctx).apply {
            gravity = Gravity.CENTER
            textSize = 13f
            setTextColor(Color.WHITE)
        }
        frame.addView(check, FrameLayout.LayoutParams(dp(26f), dp(26f), Gravity.TOP or Gravity.START).apply { setMargins(dp(5f), dp(5f), 0, 0) })
        val holder = ThumbHolder(frame, img, badge, check)
        frame.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos > 0 && pos - 1 < items.size) {
                if (selecting) toggle(items[pos - 1].id) else onOpen(items[pos - 1])
            }
        }
        frame.setOnLongClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos > 0 && pos - 1 < items.size) {
                if (selecting) toggle(items[pos - 1].id) else onLong(items[pos - 1])
            }
            true
        }
        return holder
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        if (holder !is ThumbHolder) return
        val it = items[position - 1]
        holder.badge.visibility = if (it.kind == "video") View.VISIBLE else View.GONE
        if (it.kind == "video") {
            val s = (it.durationMs ?: 0L) / 1000
            holder.badge.text = if (s > 0) "▶ " + (s / 60) + ":" + String.format("%02d", s % 60) else "▶ vidéo"
        }
        holder.image.contentDescription = (if (it.kind == "video") "Vidéo du " else "Photo du ") + it.takenAt.take(10)
        ThumbLoader.load(it.id, holder.image)
        val on = it.id in selected
        holder.check.visibility = if (selecting) View.VISIBLE else View.GONE
        holder.check.text = if (on) "✓" else ""
        holder.check.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(if (on) Color.parseColor("#4F8CFF") else Color.parseColor("#66000000"))
            setStroke(3, Color.WHITE)
        }
        holder.image.alpha = if (selecting && !on) 0.75f else 1f
        holder.itemView.contentDescription = if (selecting) (if (on) "Sélectionnée" else "Non sélectionnée") else null
    }
}
