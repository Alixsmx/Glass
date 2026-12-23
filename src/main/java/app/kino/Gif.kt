package app.kino

import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.view.*
import android.widget.*
import androidx.media3.common.util.UnstableApi
import kotlin.concurrent.thread
import kotlin.math.abs

/** Podgląd GIF-ów na pełnym ekranie; przesunięcie w bok zmienia GIF, dotknięcie chowa przyciski. */
@UnstableApi
class Gif(private val app: Main) {
  private val image = ImageView(app).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
  private val stage = GlassSource(app).apply { setBackgroundColor(Color.BLACK); addView(image, -1, -1) }
  private val title = app.label("", 16f, WHITE, 1); private val top = LinearLayout(app)
  private var list = listOf<Video>(); private var now: Video? = null
  val view = FrameLayout(app).apply { visibility = View.GONE; isClickable = true; addView(stage, -1, -1); addView(this@Gif.top, box(-1, -2, Gravity.TOP)) }
  val shown get() = now != null
  init {
    top.apply {
      gravity = Gravity.CENTER_VERTICAL; addView(app.filmGlass(stage, 23f, app.filmIcon(R.drawable.i_back, "Zamknij") { close() }), app.dp(46), app.dp(46))
      addView(title, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = app.dp(12); marginEnd = app.dp(12) })
      addView(app.filmGlass(stage, 23f, LinearLayout(app).apply {
        addView(app.filmIcon(R.drawable.i_share, "Wyślij GIF") { now?.let { app.share(it) } }, app.dp(46), app.dp(46)); addView(app.filmIcon(R.drawable.i_trash, "Usuń GIF") { now?.let { app.delete(listOf(it)) } }, app.dp(46), app.dp(46)) }), -2, app.dp(46))
    }
    val touch = GestureDetector(app, object : GestureDetector.SimpleOnGestureListener() {
      override fun onDown(e: MotionEvent) = true
      override fun onSingleTapUp(e: MotionEvent): Boolean { fade(top, top.visibility != View.VISIBLE, -12); return true }
      override fun onFling(a: MotionEvent?, b: MotionEvent, x: Float, y: Float): Boolean {
        if (abs(x) > abs(y)) list.getOrNull(list.indexOf(now) + if (x < 0) 1 else -1)?.let { open(it, list) } else if (y > 0) close(); return true }
    })
    view.setOnTouchListener { _, e -> touch.onTouchEvent(e) }
  }
  fun insets(l: Int, t: Int, r: Int) = top.setPadding(l + app.dp(12), t + app.dp(8), r + app.dp(12), 0)
  fun open(v: Video, all: List<Video>) {
    now = v; list = all; title.text = v.title; stop(); if (view.visibility != View.VISIBLE) fade(view, true); fade(top, true); app.bars()
    thread {
      val d = runCatching { ImageDecoder.decodeDrawable(ImageDecoder.createSource(app.contentResolver, v.uri)) { x, i, _ ->
        val k = maxOf(i.size.width, i.size.height) / 1600f; if (k > 1) x.setTargetSize((i.size.width / k).toInt().coerceAtLeast(1), (i.size.height / k).toInt().coerceAtLeast(1)) } }.getOrNull()
      app.runOnUiThread { if (now == v) { if (d == null) app.notice("Nie można otworzyć tego GIF-a") else { image.setImageDrawable(d); (d as? AnimatedImageDrawable)?.start() } } }
    }
  }
  private fun stop() { (image.drawable as? AnimatedImageDrawable)?.stop(); image.setImageDrawable(null) }
  fun close() { now = null; fade(view, false); stop(); app.bars() }
}
