package app.kino

import android.animation.ValueAnimator
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.*
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.*
import android.view.animation.PathInterpolator
import android.widget.*
import kotlin.math.abs

const val LIQUID = 0; const val AMOLED = 1; const val COLOR = 2
/** Motyw: płynne szkło, czysta czerń albo własny kolor. */
var look = LIQUID
/** Jasny wariant szkła i koloru; AMOLED jest zawsze czarny. */
var light = false
private var tone = 0
/** Kolory na obrazie z filmu: takie same w każdym motywie. */
const val WHITE = 0xFFF3F1EC.toInt(); const val DARK = 0xFF16120A.toInt()
val shine get() = if (look == COLOR) ACCENTS[tone] else WHITE
private val DEEP = listOf(0xFF9A5B00.toInt(), 0xFFB83E22.toInt(), 0xFF17794F.toInt(), 0xFF2563C9.toInt())
val ACCENTS = listOf(0xFFFFB23E.toInt(), 0xFFFF7A5C.toInt(), 0xFF6FD3A8.toInt(), 0xFF86B8FF.toInt())
val BG get() = if (look == AMOLED) 0xFF000000.toInt() else if (light) 0xFFF1F1F4.toInt() else 0xFF08080B.toInt()
val SURFACE get() = if (look == AMOLED) 0xFF0E0E10.toInt() else if (light) 0x12000000 else 0x1FFFFFFF
val RAISED get() = if (look == AMOLED) 0xFF1B1B1E.toInt() else if (light) 0x14000000 else 0x24FFFFFF
val TEXT get() = if (light) 0xFF17171B.toInt() else WHITE
val MUTED get() = if (light) 0xFF5E5E66.toInt() else 0xFF9A9791.toInt()
/** Napis na tle w kolorze accent. */
val INK get() = if (light) Color.WHITE else DARK
val DANGER get() = if (light) 0xFFC2321C.toInt() else 0xFFFF8A7A.toInt()
val accent get() = if (look != COLOR) TEXT else if (light) DEEP[tone] else ACCENTS[tone]
fun setLook(l: Int, color: Int, day: Boolean) { look = l.coerceIn(0, 2); tone = color % ACCENTS.size; light = day && look != AMOLED }
val EASE = PathInterpolator(0.2f, 0f, 0f, 1f)

private var titleFont: Typeface? = null
private var bodyFont: Typeface? = null
private var boldFont: Typeface? = null
private fun Context.font(file: String, weight: Int) = Typeface.Builder(assets, file).setFontVariationSettings("'wght' $weight").setWeight(weight).build()

fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()
fun Context.dpf(v: Float) = v * resources.displayMetrics.density
fun round(color: Int, radius: Float) = GradientDrawable().apply { setColor(color); cornerRadius = radius }
fun alpha(color: Int, a: Float) = (color and 0xFFFFFF) or ((a * 255).toInt() shl 24)
fun mix(a: Float, b: Float, t: Float) = a + (b - a) * t
fun box(w: Int, h: Int, g: Int = Gravity.NO_GRAVITY, l: Int = 0, t: Int = 0, r: Int = 0, b: Int = 0) =
  FrameLayout.LayoutParams(w, h, g).apply { setMargins(l, t, r, b) }

/** Miękkie przejście z tła w przezroczystość; kilka stopni, żeby nie było widać krawędzi. */
fun fadeOut(color: Int, down: Boolean, strength: Float = 1f) = GradientDrawable().apply {
  orientation = if (down) GradientDrawable.Orientation.TOP_BOTTOM else GradientDrawable.Orientation.BOTTOM_TOP
  setColors(floatArrayOf(1f, 0.99f, 0.93f, 0.76f, 0.48f, 0.21f, 0.06f, 0f).map { alpha(color, it * strength) }.toIntArray(),
    floatArrayOf(0f, 0.46f, 0.57f, 0.67f, 0.78f, 0.88f, 0.95f, 1f))
}

fun TextView.style(size: Float, color: Int = TEXT, weight: Int = 0) = apply {
  typeface = when (weight) {
    2 -> titleFont ?: context.font("title.ttf", 650).also { titleFont = it }
    1 -> boldFont ?: context.font("body.ttf", 600).also { boldFont = it }
    else -> bodyFont ?: context.font("body.ttf", 450).also { bodyFont = it }
  }
  textSize = size; setTextColor(color); fontFeatureSettings = "tnum"; includeFontPadding = false
}
fun Context.label(s: String, size: Float = 15f, color: Int = TEXT, weight: Int = 0) = TextView(this).apply {
  text = s; style(size, color, weight); setSingleLine(); ellipsize = TextUtils.TruncateAt.END
}

fun press(v: View) = v.setOnTouchListener { _, e ->
  val down = e.actionMasked == MotionEvent.ACTION_DOWN
  if (down || e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL)
    v.animate().scaleX(if (down) 0.9f else 1f).scaleY(if (down) 0.9f else 1f).setInterpolator(EASE).setDuration(if (down) 90 else 200).start()
  false
}
fun Context.icon(res: Int, name: String, pad: Int = 11, click: () -> Unit) = ImageView(this).apply {
  setImageResource(res); setColorFilter(TEXT); contentDescription = name; scaleType = ImageView.ScaleType.FIT_CENTER
  setPadding(dp(pad), dp(pad), dp(pad), dp(pad)); setOnClickListener { click() }; press(this)
}
/** Przycisk na obrazie z filmu, zawsze jasny. */
fun Context.filmIcon(res: Int, name: String, pad: Int = 11, click: () -> Unit) = icon(res, name, pad, click).apply { setColorFilter(WHITE) }
fun fade(v: View, on: Boolean, dy: Int = 0) {
  v.animate().cancel()
  if (on) {
    if (v.visibility != View.VISIBLE) { v.alpha = 0f; v.translationY = v.context.dp(dy).toFloat(); v.visibility = View.VISIBLE }
    v.animate().alpha(1f).translationY(0f).setInterpolator(EASE).setDuration(240).start()
  } else v.animate().alpha(0f).translationY(v.context.dp(dy).toFloat()).setInterpolator(EASE).setDuration(180).withEndAction { v.visibility = View.GONE }.start()
}

class Toggle(context: Context, on: Boolean) : View(context) {
  private var t = if (on) 1f else 0f
  private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
  fun set(on: Boolean) = ValueAnimator.ofFloat(t, if (on) 1f else 0f).run { duration = 220; interpolator = EASE; addUpdateListener { t = it.animatedValue as Float; invalidate() }; start() }
  override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(context.dp(40), context.dp(24))
  override fun onDraw(c: Canvas) {
    val r = height / 2f; val k = r - context.dpf(4f)
    paint.color = if (light) 0xFFC9C9D0.toInt() else 0xFF3A3A40.toInt(); c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, paint)
    paint.color = alpha(accent, t); c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, paint)
    paint.color = if (t > 0.5f) INK else WHITE; c.drawCircle(mix(r, width - r, t), r, k, paint)
  }
}

/** Cienki pasek filmu: grubieje pod palcem i pokazuje bufor. */
class Seek(context: Context, private val move: (Long, Boolean) -> Unit) : View(context) {
  var max = 0L; var buffer = 0L
  var value = 0L; private set
  var held = false; private set
  private var grow = 0f
  private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
  init { contentDescription = "Pasek postępu" }
  fun show(now: Long, all: Long, loaded: Long) { max = all; buffer = loaded; if (!held) value = now; invalidate() }
  private fun hold(on: Boolean) {
    held = on
    ValueAnimator.ofFloat(grow, if (on) 1f else 0f).run { duration = 180; interpolator = EASE; addUpdateListener { grow = it.animatedValue as Float; invalidate() }; start() }
  }
  private val edge get() = context.dpf(9f)
  override fun onTouchEvent(e: MotionEvent): Boolean {
    if (max <= 0) return false
    value = ((e.x - edge) / (width - 2 * edge) * max).toLong().coerceIn(0, max)
    when (e.actionMasked) {
      MotionEvent.ACTION_DOWN -> { parent.requestDisallowInterceptTouchEvent(true); hold(true); move(value, false) }
      MotionEvent.ACTION_MOVE -> move(value, false)
      MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { move(value, true); hold(false) }
    }
    invalidate(); return true
  }
  override fun onDraw(c: Canvas) {
    val h = context.dpf(mix(1.5f, 3.5f, grow)); val y = height / 2f; val w = width - 2 * edge
    fun line(part: Float, color: Int) { paint.color = color; c.drawRoundRect(edge, y - h, edge + w * part.coerceIn(0f, 1f), y + h, h, h, paint) }
    line(1f, 0x33FFFFFF)
    if (max <= 0) return
    line(buffer / max.toFloat(), 0x40FFFFFF); val p = (value / max.toFloat()).coerceIn(0f, 1f); line(p, shine)
    c.drawCircle(edge + w * p, y, context.dpf(mix(5f, 8f, grow)), paint)
  }
}

/** Przycisk, w którym pauza płynnie przechodzi w trójkąt, a wokół kręci się bufor. */
class PlayButton(context: Context, private val disc: Boolean = true) : View(context) {
  private val back = disc && look == COLOR
  private var t = 0f; private var playing = false; private var anim: ValueAnimator? = null
  var busy = false; set(v) { if (field != v) { field = v; invalidate() } }
  private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
  private val path = Path()
  init { contentDescription = "Odtwórz"; press(this) }
  fun set(on: Boolean) {
    if (on == playing) return
    playing = on; contentDescription = if (on) "Pauza" else "Odtwórz"
    anim?.cancel()
    anim = ValueAnimator.ofFloat(t, if (on) 1f else 0f).apply { duration = 220; interpolator = EASE; addUpdateListener { t = it.animatedValue as Float; invalidate() }; start() }
  }
  override fun onDraw(c: Canvas) {
    val cx = width / 2f; val cy = height / 2f; val r = minOf(cx, cy)
    if (back) { paint.style = Paint.Style.FILL; paint.color = shine; c.drawCircle(cx, cy, r * 0.86f, paint) }
    val s = r * if (back) 0.30f else if (disc) 0.34f else 0.42f
    paint.style = Paint.Style.FILL_AND_STROKE; paint.strokeWidth = s * 0.22f; paint.color = if (back) DARK else WHITE
    val x = cx + s * 0.18f * (1 - t); path.rewind()
    // lewa i prawa połowa trójkąta (t=0) oraz dwie belki (t=1)
    val a = mix(0f, -s * 0.22f, t); val b = mix(0f, s * 0.22f, t); val half = mix(s * 0.5f, s, t)
    path.moveTo(x - s * 0.85f, cy - s); path.lineTo(x + a, cy - half); path.lineTo(x + a, cy + half); path.lineTo(x - s * 0.85f, cy + s); path.close()
    path.moveTo(x + b, cy - half); path.lineTo(x + s * 0.85f, cy - s * t); path.lineTo(x + s * 0.85f, cy + s * t); path.lineTo(x + b, cy + half); path.close()
    c.drawPath(path, paint)
    if (busy) {
      paint.style = Paint.Style.STROKE; paint.strokeWidth = context.dpf(2f); paint.color = WHITE; val o = paint.strokeWidth
      c.drawArc(cx - r + o, cy - r + o, cx + r - o, cy + r - o, System.currentTimeMillis() % 900 * 0.4f, 90f, false, paint); postInvalidateOnAnimation()
    }
  }
}

fun blend(a: Int, b: Int, t: Float) = Color.rgb(mix(Color.red(a).toFloat(), Color.red(b).toFloat(), t).toInt(),
  mix(Color.green(a).toFloat(), Color.green(b).toFloat(), t).toInt(), mix(Color.blue(a).toFloat(), Color.blue(b).toFloat(), t).toInt())

/** Mały panel z dołu. Można go zsunąć palcem, trzymając za nagłówek. */
class Sheet(private val app: Activity, title: String) {
  private val dialog = Dialog(app, android.R.style.Theme_Material_Dialog_NoActionBar)
  private val list = LinearLayout(app).apply { orientation = LinearLayout.VERTICAL; setPadding(app.dp(8), 0, app.dp(8), app.dp(10)) }
  private val scroll = object : ScrollView(app) {
    override fun onMeasure(w: Int, h: Int) = super.onMeasure(w, View.MeasureSpec.makeMeasureSpec((app.resources.displayMetrics.heightPixels * 0.62f).toInt(), View.MeasureSpec.AT_MOST))
  }.apply { isVerticalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER; addView(list) }
  private val panel = LinearLayout(app).apply {
    orientation = LinearLayout.VERTICAL; isClickable = true; clipToOutline = true
    background = Pane(this, null, app.dpf(28f)); animate().setUpdateListener { invalidate() }
  }
  private var closing = false
  init {
    val grip = LinearLayout(app).apply {
      orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
      addView(View(app).apply { background = round(alpha(TEXT, 0.2f), app.dpf(2f)) }, LinearLayout.LayoutParams(app.dp(32), app.dp(4)).apply { topMargin = app.dp(10) })
      addView(app.label(title, 19f, TEXT, 2), LinearLayout.LayoutParams(-1, -2).apply { setMargins(app.dp(20), app.dp(12), app.dp(20), app.dp(12)) })
    }
    var y = 0f
    grip.setOnTouchListener { _, e ->
      when (e.actionMasked) {
        MotionEvent.ACTION_DOWN -> y = e.rawY
        MotionEvent.ACTION_MOVE -> { panel.translationY = (e.rawY - y).coerceAtLeast(0f); panel.invalidate() }
        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
          if (panel.translationY > app.dp(70)) close() else panel.animate().translationY(0f).setInterpolator(EASE).setDuration(200).start()
      }
      true
    }
    panel.addView(grip, -1, -2); panel.addView(scroll, -1, -2)
  }
  fun row(icon: Int, name: String, value: String? = null, toggle: Boolean? = null, tint: Int = TEXT, click: (Sheet) -> Any?) {
    val end: View? = if (toggle != null) Toggle(app, toggle) else value?.let { app.label(it, 14f, accent, 1) }
    list.addView(LinearLayout(app).apply {
      gravity = Gravity.CENTER_VERTICAL; setPadding(app.dp(12), 0, app.dp(12), 0); press(this)
      addView(ImageView(app).apply { setImageResource(icon); setColorFilter(tint) }, app.dp(22), app.dp(22))
      addView(app.label(name, 15f, tint), LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = app.dp(14); marginEnd = app.dp(10) })
      end?.let { addView(it) }
      setOnClickListener { when (val new = click(this@Sheet)) { is Boolean -> (end as? Toggle)?.set(new); is String -> (end as? TextView)?.text = new } }
    }, -1, app.dp(48))
  }
  /** Pigułki w kilku kolumnach zamiast długiej listy. */
  fun chips(names: List<String>, selected: Int, columns: Int = 4, click: (Int) -> Unit) = names.indices.chunked(columns).forEach { part ->
    list.addView(LinearLayout(app).apply {
      part.forEach { i ->
        addView(app.label(names[i], 14f, if (i == selected) INK else TEXT, 1).apply {
          gravity = Gravity.CENTER; background = round(if (i == selected) accent else RAISED, app.dpf(14f)); press(this); setOnClickListener { click(i); close() }
        }, LinearLayout.LayoutParams(0, app.dp(44), 1f).apply { setMargins(app.dp(4), app.dp(4), app.dp(4), app.dp(4)) })
      }
      repeat(columns - part.size) { addView(View(app), LinearLayout.LayoutParams(0, 1, 1f).apply { setMargins(app.dp(4), 0, app.dp(4), 0) }) }
    }, -1, -2)
  }
  fun note(s: String, color: Int = MUTED) = list.addView(app.label(s, 14f, color).apply { isSingleLine = false; setLineSpacing(0f, 1.25f); setPadding(app.dp(12), 0, app.dp(12), app.dp(12)) }, -1, -2)
  fun field(hint: String, value: String): EditText = EditText(app).apply {
    style(15f); setHint(hint); setHintTextColor(MUTED); setSingleLine(); setText(value); background = round(RAISED, app.dpf(14f))
    setPadding(app.dp(14), 0, app.dp(14), 0)
    list.addView(this, LinearLayout.LayoutParams(-1, app.dp(48)).apply { setMargins(app.dp(4), 0, app.dp(4), app.dp(8)) })
  }
  fun button(name: String, click: () -> Unit) = list.addView(app.label(name, 15f, INK, 1).apply {
    gravity = Gravity.CENTER; background = round(accent, app.dpf(14f)); press(this); setOnClickListener { click(); close() }
  }, LinearLayout.LayoutParams(-1, app.dp(48)).apply { setMargins(app.dp(4), app.dp(4), app.dp(4), 0) })
  fun add(v: View, h: Int) = list.addView(v, LinearLayout.LayoutParams(-1, h).apply { setMargins(app.dp(4), 0, app.dp(4), 0) })
  fun clear() = list.removeAllViews()

  fun close() {
    if (closing) return
    closing = true
    panel.animate().translationY(panel.height + app.dp(40).toFloat()).setInterpolator(EASE).setDuration(200).withEndAction { if (!app.isDestroyed) dialog.dismiss() }.start()
  }
  /** Najpierw kopia ekranu na szkło, potem panel. */
  fun show(): Sheet { Frost.take(app) { page -> if (!app.isFinishing && !closing) { panel.background = Pane(panel, page, app.dpf(28f)); open() } }; return this }
  private fun open() {
    val wide = minOf(app.resources.displayMetrics.widthPixels - app.dp(20), app.dp(420))
    dialog.setContentView(FrameLayout(app).apply {
      addView(panel, box(wide, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, 0, app.dp(20), 0, app.dp(10))); setOnClickListener { close() }
    })
    dialog.setOnKeyListener { _, key, e -> (key == KeyEvent.KEYCODE_BACK).also { if (it && e.action == KeyEvent.ACTION_UP) close() } }
    dialog.window?.apply {
      setBackgroundDrawable(ColorDrawable(0)); setLayout(-1, -1); setDimAmount(if (look == AMOLED) 0.6f else 0.32f); setWindowAnimations(0)
      setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
      // Bez tego panel otwarty w odtwarzaczu na chwilę przywracałby paski systemowe.
      setFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
      @Suppress("DEPRECATION")
      decorView.systemUiVisibility = app.window.decorView.systemUiVisibility and (View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY)
    }
    dialog.show()
    dialog.window?.clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
    panel.translationY = app.dp(280).toFloat(); panel.alpha = 0f
    panel.animate().translationY(0f).alpha(1f).setInterpolator(EASE).setDuration(300).start()
  }
}
/** Wybór fragmentu filmu dwoma uchwytami. */
class Span(context: Context, private val max: Long, private val move: (Boolean, Long) -> Unit) : View(context) {
  var from = 0L; var to = 0L; private var first = true; private val paint = Paint(Paint.ANTI_ALIAS_FLAG); private val edge get() = context.dpf(14f)
  private fun x(t: Long) = edge + (width - 2 * edge) * t / max
  init { contentDescription = "Zakres fragmentu" }
  override fun onTouchEvent(e: MotionEvent): Boolean {
    val t = ((e.x - edge) / (width - 2 * edge) * max).toLong().coerceIn(0, max)
    if (e.actionMasked == MotionEvent.ACTION_DOWN) { parent.requestDisallowInterceptTouchEvent(true); first = if (from == to) e.x < x(from) else abs(e.x - x(from)) < abs(e.x - x(to)) }
    move(first, t); return true
  }
  override fun onDraw(c: Canvas) {
    val y = height / 2f; val h = context.dpf(3f); paint.color = RAISED; c.drawRoundRect(edge, y - h, width - edge, y + h, h, h, paint)
    paint.color = accent; c.drawRect(x(from), y - h, x(to), y + h, paint)
    for (t in longArrayOf(from, to)) { val w = context.dpf(5f); c.drawRoundRect(x(t) - w, y - context.dpf(13f), x(t) + w, y + context.dpf(13f), w, w, paint) }
  }
}

/** Zakładki w jednej szklanej pigułce, przewijane w bok. */
class Kinds(context: Context, names: List<String>, private val pick: (Int) -> Unit) : HorizontalScrollView(context) {
  private val line = LinearLayout(context).apply { setPadding(context.dp(4), context.dp(4), context.dp(4), context.dp(4)) }
  init {
    isHorizontalScrollBarEnabled = false; overScrollMode = OVER_SCROLL_NEVER; addView(line, -2, -1)
    names.forEachIndexed { i, n -> line.addView(context.label(n, 14f, TEXT, 1).apply { gravity = Gravity.CENTER; setPadding(context.dp(12), 0, context.dp(12), 0); press(this); setOnClickListener { select(i); pick(i) } }, -2, -1) }
    select(0)
  }
  fun select(i: Int) {
    for (k in 0 until line.childCount) (line.getChildAt(k) as TextView).apply { isSelected = k == i; background = if (k == i) round(accent, context.dpf(18f)) else null; setTextColor(if (k == i) INK else TEXT) }
    line.getChildAt(i).let { smoothScrollTo(it.left + it.width / 2 - width / 2, 0) }
  }
}
fun Activity.sheet(title: String, build: Sheet.() -> Unit) = Sheet(this, title).apply(build).show()
