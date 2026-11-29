package fr.phototheque.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.MediaController
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.VideoView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.AppCompatImageView
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Image zoomable : pincer pour zoomer, double toucher, glisser pour se déplacer quand on a zoomé. */
class ZoomImageView(ctx: Context) : AppCompatImageView(ctx) {
    var onSwipe: ((Int) -> Unit)? = null
    var onTap: (() -> Unit)? = null
    var onLong: (() -> Unit)? = null

    private val m = Matrix()
    private var baseScale = 1f
    private var scale = 1f

    init {
        scaleType = ScaleType.MATRIX
    }

    val isZoomed: Boolean get() = scale > 1.02f

    override fun setImageBitmap(bm: Bitmap?) {
        super.setImageBitmap(bm)
        post { fit() }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        fit()
    }

    private fun fit() {
        val d = drawable ?: return
        if (width == 0 || height == 0) return
        val dw = d.intrinsicWidth.toFloat()
        val dh = d.intrinsicHeight.toFloat()
        baseScale = min(width / dw, height / dh)
        scale = 1f
        m.reset()
        m.postScale(baseScale, baseScale)
        m.postTranslate((width - dw * baseScale) / 2f, (height - dh * baseScale) / 2f)
        imageMatrix = m
    }

    private fun clamp() {
        val d = drawable ?: return
        val r = RectF(0f, 0f, d.intrinsicWidth.toFloat(), d.intrinsicHeight.toFloat())
        m.mapRect(r)
        var dx = 0f
        var dy = 0f
        if (r.width() <= width) dx = (width - r.width()) / 2f - r.left
        else if (r.left > 0) dx = -r.left
        else if (r.right < width) dx = width - r.right
        if (r.height() <= height) dy = (height - r.height()) / 2f - r.top
        else if (r.top > 0) dy = -r.top
        else if (r.bottom < height) dy = height - r.bottom
        m.postTranslate(dx, dy)
        imageMatrix = m
    }

    private fun zoomBy(f: Float, fx: Float, fy: Float) {
        val target = (scale * f).coerceIn(1f, 5f)
        val k = target / scale
        scale = target
        m.postScale(k, k, fx, fy)
        clamp()
    }

    private val scaler = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            zoomBy(detector.scaleFactor, detector.focusX, detector.focusY)
            return true
        }
    })

    private val gestures = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean = true
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean { onTap?.invoke(); return true }
        override fun onLongPress(e: MotionEvent) { onLong?.invoke() }
        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (isZoomed) fit() else zoomBy(2.5f, e.x, e.y)
            return true
        }
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
            if (!isZoomed) return false
            m.postTranslate(-distanceX, -distanceY)
            clamp()
            return true
        }
        override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
            if (isZoomed || e1 == null) return false
            val dx = e2.x - e1.x
            if (abs(dx) > width * 0.15f && abs(velocityX) > abs(velocityY)) {
                onSwipe?.invoke(if (dx < 0) 1 else -1)
                return true
            }
            return false
        }
    })

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaler.onTouchEvent(event)
        gestures.onTouchEvent(event)
        return true
    }
}

/** Visionneuse plein écran : uniquement pour consulter. Appui long : menu de modification. */
class ViewerActivity : AppCompatActivity() {

    private var items: List<LibItem> = emptyList()
    private var index = 0
    private var job: Job? = null

    private lateinit var image: ZoomImageView
    private lateinit var video: VideoView
    private lateinit var playBtn: TextView
    private lateinit var spinner: ProgressBar
    private lateinit var topBar: LinearLayout
    private lateinit var title: TextView
    private lateinit var hint: TextView

    private fun dp(v: Float): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        items = LibraryState.items
        index = intent.getIntExtra(EXTRA_INDEX, 0).coerceIn(0, maxOf(0, items.size - 1))
        if (items.isEmpty()) { finish(); return }

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK); fitsSystemWindows = true }
        image = ZoomImageView(this)
        root.addView(image, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        video = VideoView(this).apply { visibility = View.GONE }
        root.addView(video, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        spinner = ProgressBar(this)
        root.addView(spinner, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        playBtn = TextView(this).apply {
            text = "▶"
            textSize = 34f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.parseColor("#99000000")) }
            contentDescription = "Lire la vidéo"
            setOnClickListener { playVideo() }
        }
        root.addView(playBtn, FrameLayout.LayoutParams(dp(84f), dp(84f), Gravity.CENTER))

        topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#80000000"))
            setPadding(dp(8f), dp(8f), dp(16f), dp(8f))
        }
        topBar.addView(ImageButton(this).apply {
            setImageResource(R.drawable.ic_back)
            setBackgroundColor(Color.TRANSPARENT)
            contentDescription = "Retour"
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(dp(48f), dp(48f)))
        title = TextView(this).apply { setTextColor(Color.WHITE); textSize = 15f }
        topBar.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        topBar.addView(ImageButton(this).apply {
            setImageResource(R.drawable.ic_settings)
            setBackgroundColor(Color.TRANSPARENT)
            contentDescription = "Modifier (tags, détails…)"
            setOnClickListener { actions() }
        }, LinearLayout.LayoutParams(dp(48f), dp(48f)))
        root.addView(topBar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))

        hint = TextView(this).apply {
            text = "Glisse pour changer de photo · appui long pour modifier"
            setTextColor(Color.parseColor("#C9CDD4"))
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(dp(12f), dp(10f), dp(12f), dp(14f))
            setBackgroundColor(Color.parseColor("#66000000"))
        }
        root.addView(hint, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        setContentView(root)

        image.onSwipe = { d -> go(d) }
        image.onTap = { toggleBars() }
        image.onLong = { actions() }
        show()
    }

    private fun toggleBars() {
        val v = if (topBar.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        topBar.visibility = v
        hint.visibility = v
    }

    private fun go(delta: Int) {
        val t = index + delta
        if (t < 0 || t >= items.size) return
        index = t
        show()
    }

    private fun show() {
        val it = items[index]
        stopVideo()
        title.text = (index + 1).toString() + " / " + items.size + "   " + frDate(it.takenAt)
        playBtn.visibility = if (it.kind == "video") View.VISIBLE else View.GONE
        image.setImageDrawable(null)
        spinner.visibility = View.VISIBLE
        job?.cancel()
        val id = it.id
        job = lifecycleScope.launch {
            val bmp = withContext(Dispatchers.IO) {
                try {
                    Api.previewBytes(id)?.let { b ->
                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeByteArray(b, 0, b.size, bounds)
                        var sample = 1
                        while (max(bounds.outWidth, bounds.outHeight) / sample > 2560) sample *= 2
                        BitmapFactory.decodeByteArray(b, 0, b.size, BitmapFactory.Options().apply { inSampleSize = sample })
                    }
                } catch (e: Exception) { null }
            }
            spinner.visibility = View.GONE
            if (index < items.size && items[index].id == id) {
                if (bmp != null) image.setImageBitmap(bmp)
                else android.widget.Toast.makeText(this@ViewerActivity, "Aperçu indisponible (hors ligne ?)", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun playVideo() {
        val it = items[index]
        playBtn.visibility = View.GONE
        spinner.visibility = View.VISIBLE
        video.visibility = View.VISIBLE
        val mc = MediaController(this)
        mc.setAnchorView(video)
        video.setMediaController(mc)
        video.setOnPreparedListener { spinner.visibility = View.GONE; image.visibility = View.INVISIBLE; video.start() }
        video.setOnErrorListener { _, _, _ ->
            spinner.visibility = View.GONE
            android.widget.Toast.makeText(this, "Lecture impossible.", android.widget.Toast.LENGTH_LONG).show()
            stopVideo()
            true
        }
        video.setOnCompletionListener { stopVideo() }
        video.setVideoURI(Uri.parse(Api.originalUrl(it.id)), Api.authHeaders())
    }

    private fun stopVideo() {
        if (video.visibility == View.VISIBLE) {
            video.stopPlayback()
            video.visibility = View.GONE
        }
        image.visibility = View.VISIBLE
        if (index < items.size && items[index].kind == "video") playBtn.visibility = View.VISIBLE
    }

    private fun actions() {
        if (index >= items.size) return
        MediaActions(this).show(items[index]) { removed ->
            if (removed) {
                items = items.filterIndexed { i, _ -> i != index }
                LibraryState.items = items
                if (items.isEmpty()) finish() else { index = index.coerceAtMost(items.size - 1); show() }
            }
        }
    }

    override fun onPause() {
        super.onPause()
        if (::video.isInitialized && video.visibility == View.VISIBLE) video.pause()
    }

    private fun frDate(s: String): String = try {
        val d = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).parse(s)
        java.text.SimpleDateFormat("d MMM yyyy · HH:mm", java.util.Locale.FRANCE).format(d!!)
    } catch (e: Exception) { s }

    companion object {
        const val EXTRA_INDEX = "index"
    }
}
