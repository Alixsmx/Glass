package app.kino

import android.content.Context
import android.graphics.*
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.util.Size
import android.view.*
import android.widget.*
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import java.util.concurrent.Executors

const val MP4 = 1; const val GIF = 2; const val OTHER = 3
data class Video(val uri: Uri, val name: String, val size: Long, val duration: Long = 0, val kind: Int = MP4, val mine: Boolean = false, val shape: String = "") {
  val title get() = name.substringBeforeLast('.').replace('_', ' ').trim().ifEmpty { "Film" }
}

sealed class Item(val key: String, val wide: Boolean = false) {
  data class Resume(val video: Video, val position: Long) : Item("resume", true)
  /** picked: null poza zaznaczaniem. */
  data class Clip(val video: Video, val progress: Float, val picked: Boolean? = null) : Item(video.uri.toString())
  data class Album(val name: String, val count: Int, val cover: Uri?) : Item("album:$name")
  data class News(val update: Update, val percent: Int?) : Item("news", true)
  object Add : Item("add")
  data class Empty(val icon: Int, val text: String, val action: String?) : Item("empty", true)
}

/** Miniatury: pamięć podręczna, systemowa miniatura, a gdy jej brak – klatka z filmu. */
class Thumbs(private val context: Context, private val ready: () -> Unit) {
  private val pool = Executors.newFixedThreadPool(3); private val ui = Handler(Looper.getMainLooper())
  private val cache = object : LruCache<Uri, Bitmap>((Runtime.getRuntime().maxMemory() / 8).toInt()) { override fun sizeOf(k: Uri, b: Bitmap) = b.byteCount }
  private val tones = java.util.concurrent.ConcurrentHashMap<Uri, Int>()
  /** Kolor wczytanej miniatury; null, gdy jeszcze jej nie ma. */
  fun tone(uri: Uri): Int? = tones[uri] ?: cache.get(uri)?.let { b -> tone(b).also { tones[uri] = it } }
  private val failed = java.util.Collections.synchronizedSet(HashSet<Uri>())
  fun into(view: Thumb, uri: Uri?) {
    if (view.tag == uri && (uri == null || view.drawable != null)) return
    view.tag = uri; view.animate().cancel(); view.imageAlpha = 255
    val kept = uri?.let { cache.get(it) }; if (kept == null) view.setImageDrawable(null) else view.setImageBitmap(kept)
    if (uri == null || kept != null || uri in failed || pool.isShutdown) return
    pool.execute {
      if (view.tag != uri) return@execute // komórka zdążyła odjechać
      val bitmap = runCatching { context.contentResolver.loadThumbnail(uri, Size(512, 320), null) }.getOrNull() ?: frame(uri)
      if (bitmap == null) failed.add(uri) else cache.put(uri, bitmap)
      ui.post { if (view.tag == uri && bitmap != null) { view.setImageBitmap(bitmap); ready()
        android.animation.ObjectAnimator.ofInt(view, "imageAlpha", 0, 255).setDuration(220).start() } }
    }
  }
  private fun frame(uri: Uri): Bitmap? = MediaMetadataRetriever().let { m ->
    try { m.setDataSource(context, uri)
      val time = (m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0) * 100
      m.getScaledFrameAtTime(time, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 512, 320)
    } catch (e: Exception) { null } finally { runCatching { m.release() } }
  }
  fun stop() = pool.shutdownNow()
}

class Thumb(context: Context, private val ratio: Float) : ImageView(context) {
  var tagText = ""; var progress = 0f; var picked: Boolean? = null; var empty = R.drawable.i_film
  private val paint = Paint(Paint.ANTI_ALIAS_FLAG); private val font = TextView(context).style(11.5f, WHITE, 1).paint
  init { scaleType = ScaleType.CENTER_CROP; background = round(if (look == AMOLED) SURFACE else if (light) 0xFFDFDFE5.toInt() else 0xFF17171C.toInt(), context.dpf(18f)); clipToOutline = true
    if (look != AMOLED) foreground = android.graphics.drawable.GradientDrawable().apply { cornerRadius = context.dpf(18f); setStroke(context.dp(1), 0x17FFFFFF) } }
  override fun onMeasure(w: Int, h: Int) { val x = MeasureSpec.getSize(w); setMeasuredDimension(x, (x * ratio).toInt()) }
  override fun onDraw(c: Canvas) {
    if (drawable == null) context.getDrawable(empty)!!.run { val s = context.dp(28); setTint(alpha(app.kino.TEXT, 0.33f))
      setBounds((this@Thumb.width - s) / 2, (this@Thumb.height - s) / 2, (this@Thumb.width + s) / 2, (this@Thumb.height + s) / 2); draw(c) }
    super.onDraw(c)
    if (tagText.isNotEmpty()) {
      val m = context.dpf(7f); val p = context.dpf(6f); val w = font.measureText(tagText); val h = context.dpf(20f); val b = height - m - if (progress > 0) context.dpf(3f) else 0f
      paint.color = 0xA6000000.toInt(); c.drawRoundRect(width - m - w - 2 * p, b - h, width - m, b, h / 3, h / 3, paint)
      font.color = WHITE; c.drawText(tagText, width - m - p - w, b - h / 2 - (font.ascent() + font.descent()) / 2, font)
    }
    if (progress > 0) {
      val h = context.dpf(3f); paint.color = 0x66000000; c.drawRect(0f, height - h, width.toFloat(), height.toFloat(), paint)
      paint.color = shine; c.drawRect(0f, height - h, width * progress, height.toFloat(), paint)
    }
    picked?.let { on ->
      val r = context.dpf(11f); val x = context.dpf(9f) + r; paint.color = if (on) 0x73000000 else 0x33000000; c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
      paint.color = if (on) shine else 0x66000000; c.drawCircle(x, x, r, paint); paint.style = Paint.Style.STROKE; paint.strokeWidth = context.dpf(if (on) 2.2f else 1.6f); paint.strokeCap = Paint.Cap.ROUND; paint.color = if (on) DARK else WHITE
      if (on) { c.drawLine(x - r * 0.42f, x + r * 0.04f, x - r * 0.1f, x + r * 0.36f, paint); c.drawLine(x - r * 0.1f, x + r * 0.36f, x + r * 0.45f, x - r * 0.3f, paint) } else c.drawCircle(x, x, r, paint)
      paint.style = Paint.Style.FILL
    }
  }
}

class Library(private val app: Main, private val tap: (Item) -> Unit, private val hold: (Item) -> Unit) : ListAdapter<Item, Library.Cell>(object : DiffUtil.ItemCallback<Item>() {
  override fun areItemsTheSame(a: Item, b: Item) = a.key == b.key
  override fun areContentsTheSame(a: Item, b: Item) = a == b
  override fun getChangePayload(a: Item, b: Item) = Unit // bez mrugania przy zaznaczaniu
}) {
  val thumbs = Thumbs(app) { loaded?.invoke() }
  class Cell(view: View, val thumb: Thumb?, val name: TextView, val info: TextView) : RecyclerView.ViewHolder(view)
  val spans = object : GridLayoutManager.SpanSizeLookup() { override fun getSpanSize(i: Int) = if (i < itemCount && getItem(i).wide) app.columns() else 1 }
  fun uri(i: Int) = when (val x = getItem(i)) { is Item.Resume -> x.video.uri; is Item.Clip -> x.video.uri; is Item.Album -> x.cover; else -> null }
  var loaded: (() -> Unit)? = null
  override fun getItemViewType(i: Int) = when (getItem(i)) { is Item.Resume -> 0; is Item.Empty -> 1; is Item.News -> 3; else -> 2 }

  override fun onCreateViewHolder(parent: ViewGroup, type: Int): Cell {
    val name = app.label("", if (type == 0) 18f else 14f, if (type == 0) WHITE else TEXT, if (type == 0) 2 else 1); val info = app.label("", 12.5f, if (type == 0) 0xFFD6D3CC.toInt() else MUTED)
    val cell = when (type) {
      0 -> {
        val wide = app.resources.configuration.orientation == 2; val thumb = Thumb(app, if (wide) 0.26f else 0.54f)
        Cell(FrameLayout(app).apply {
          addView(thumb, box(-1, -2)); clipToOutline = true; background = round(DARK, app.dpf(24f)); foreground = GlassView.rim(app.dpf(24f), app.dpf(1f))
          addView(LinearLayout(app).apply {
            gravity = Gravity.CENTER_VERTICAL or Gravity.BOTTOM; background = fadeOut(0xFF08080B.toInt(), false, 0.92f); setPadding(app.dp(16), app.dp(56), app.dp(14), app.dp(16))
            addView(LinearLayout(app).apply { orientation = LinearLayout.VERTICAL; addView(name); addView(info, LinearLayout.LayoutParams(-2, -2).apply { topMargin = app.dp(5) }) }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(PlayButton(app).apply { isClickable = false; setOnTouchListener(null); if (look != COLOR) background = round(0x33FFFFFF, app.dpf(24f)) }, LinearLayout.LayoutParams(app.dp(48), app.dp(48)).apply { marginStart = app.dp(10) })
          }, box(-1, -2, Gravity.BOTTOM, 0, 0, 0, app.dp(3)))
        }, thumb, name, info)
      }
      1 -> Cell(LinearLayout(app).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(app.dp(32), app.dp(110), app.dp(32), 0)
        addView(ImageView(app).apply { setColorFilter(MUTED) }, app.dp(44), app.dp(44))
        name.apply { isSingleLine = false; gravity = Gravity.CENTER; setTextColor(MUTED); setLineSpacing(0f, 1.25f); setPadding(0, app.dp(14), 0, app.dp(18)) }; addView(name, -1, -2)
        info.apply { style(14.5f, INK, 1); background = round(accent, app.dpf(14f)); setPadding(app.dp(20), app.dp(13), app.dp(20), app.dp(13)) }; addView(info)
      }, null, name, info)
      3 -> Cell(LinearLayout(app).apply {
        gravity = Gravity.CENTER_VERTICAL; background = round(if (look == AMOLED) SURFACE else if (light) 0x99FFFFFF.toInt() else 0x24FFFFFF, app.dpf(22f)); clipToOutline = true; foreground = GlassView.rim(app.dpf(22f), app.dpf(1f)); setPadding(app.dp(16), app.dp(12), app.dp(12), app.dp(12))
        addView(LinearLayout(app).apply { orientation = LinearLayout.VERTICAL; addView(name); addView(info, LinearLayout.LayoutParams(-2, -2).apply { topMargin = app.dp(4) }) }, LinearLayout.LayoutParams(0, -2, 1f))
        addView(app.label("Aktualizuj", 14f, INK, 1).apply { background = round(accent, app.dpf(19f)); gravity = Gravity.CENTER; setPadding(app.dp(16), 0, app.dp(16), 0) }, LinearLayout.LayoutParams(-2, app.dp(38)).apply { marginStart = app.dp(10) })
      }, null, name, info)
      else -> { val thumb = Thumb(app, 0.62f); Cell(LinearLayout(app).apply {
        orientation = LinearLayout.VERTICAL; addView(thumb, -1, -2); setPadding(0, 0, 0, app.dp(6))
        addView(name, LinearLayout.LayoutParams(-1, -2).apply { setMargins(app.dp(3), app.dp(9), app.dp(3), 0) }); addView(info, LinearLayout.LayoutParams(-1, -2).apply { setMargins(app.dp(3), app.dp(4), app.dp(3), 0) })
      }, thumb, name, info) }
    }
    val gap = app.dp(6); cell.itemView.layoutParams = RecyclerView.LayoutParams(-1, -2).apply { setMargins(gap, gap, gap, gap) }
    if (type != 1) press2(cell.itemView)
    (if (type == 1) info else cell.itemView).setOnClickListener { cell.bindingAdapterPosition.takeIf { it >= 0 }?.let { tap(getItem(it)) } }
    if (type != 1) cell.itemView.setOnLongClickListener { cell.bindingAdapterPosition.takeIf { it >= 0 }?.let { hold(getItem(it)) }; true }
    return cell
  }
  private fun press2(v: View) = v.setOnTouchListener { _, e ->
    if (e.actionMasked == 0) v.animate().scaleX(0.97f).scaleY(0.97f).setInterpolator(EASE).setDuration(110).start()
    else if (e.actionMasked == 1 || e.actionMasked == 3) v.animate().scaleX(1f).scaleY(1f).setInterpolator(EASE).setDuration(180).start()
    false
  }

  override fun onBindViewHolder(cell: Cell, i: Int) {
    val x = getItem(i); cell.itemView.scaleX = 1f; cell.itemView.scaleY = 1f
    when (x) {
      is Item.Resume -> { cell.name.text = x.video.title; val left = (x.video.duration - x.position) / 60000
        cell.info.text = if (left < 1) "Zostało mniej niż minuta" else "Zostało $left min"; cell.thumb!!.progress = x.position / x.video.duration.toFloat(); image(cell, x.video.uri) }
      is Item.Clip -> { cell.name.text = x.video.title; cell.info.text = if (x.video.shape.isEmpty()) size(x.video.size) else x.video.shape; cell.thumb!!.tagText = if (x.video.kind == GIF) "GIF · ${size(x.video.size)}" else Player.clock(x.video.duration); cell.thumb.picked = x.picked; cell.itemView.isSelected = x.picked == true; cell.thumb.progress = x.progress; cell.thumb.empty = R.drawable.i_film; image(cell, x.video.uri) }
      is Item.Album -> { cell.name.text = x.name; cell.info.text = films(x.count); cell.thumb!!.picked = null; cell.thumb.tagText = ""; cell.thumb.progress = 0f
        cell.thumb.empty = if (x.name == FAV) R.drawable.i_heart else R.drawable.i_playlist; image(cell, x.cover) }
      is Item.Add -> { cell.name.text = "Nowa playlista"; cell.info.text = "Utwórz"; cell.thumb!!.picked = null; cell.thumb.tagText = ""; cell.thumb.progress = 0f; cell.thumb.empty = R.drawable.i_plus; image(cell, null) }
      is Item.News -> { cell.name.text = "Nowa wersja ${x.update.version}"; cell.info.text = if (x.percent == null) "${size(x.update.size)} · Zobacz, co nowego" else "Pobieranie ${x.percent}%" }
      is Item.Empty -> { ((cell.itemView as ViewGroup).getChildAt(0) as ImageView).setImageResource(x.icon); cell.name.text = x.text; cell.info.text = x.action; cell.info.visibility = if (x.action == null) View.GONE else View.VISIBLE }
    }
  }
  private fun image(cell: Cell, uri: Uri?) { thumbs.into(cell.thumb!!, uri); cell.thumb.invalidate() }
  companion object { fun size(b: Long) = if (b >= 1_000_000_000) "%.1f GB".format(b / 1e9).replace('.', ',') else if (b in 1..999_999) "${(b / 1000).coerceAtLeast(1)} KB" else "${(b / 1e6).toInt()} MB"
    fun files(n: Int) = if (n == 1) "plik" else if (n % 10 in 2..4 && n % 100 !in 12..14) "pliki" else "plików" }
  private fun films(n: Int) = "$n " + if (n == 1) "film" else if (n % 10 in 2..4 && n % 100 !in 12..14) "filmy" else "filmów"
}
