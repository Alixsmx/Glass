package app.kino

import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.graphics.*
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.*
import android.widget.FrameLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.exp

/** Szklana powierzchnia w bieżącym motywie: w AMOLED czarna z cienkim refleksem. */
fun Context.glass(source: GlassSource, corner: Float, child: View? = null, day: Boolean = light) = GlassView(this).apply {
  setShape(dpf(corner), true); setTint(if (look == AMOLED) 0xF0000000.toInt() else if (day) 0x73FFFFFF else 0x4D101015); if (look == AMOLED) setSeeThrough()
  child?.let { addView(it) }; setSource(source)
}

/** Szkło na obrazie z filmu, zawsze ciemne. */
fun Context.filmGlass(source: GlassSource, corner: Float, child: View? = null) = glass(source, corner, child, false)

/** Zanikanie zawartości u góry i u dołu; tło pod spodem zostaje widoczne. */
class FadeFrame(context: Context) : FrameLayout(context) {
  private var top = 0; private var bottom = 0
  private val up = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }; private val down = Paint(up)
  private val stops = floatArrayOf(0f, 0.55f, 0.66f, 0.76f, 0.86f, 0.94f, 1f)
  private val shades = floatArrayOf(0f, 0.02f, 0.1f, 0.3f, 0.62f, 0.9f, 1f).map { alpha(Color.BLACK, it) }.toIntArray()
  fun edges(t: Int, b: Int) { top = t; bottom = b; up.shader = LinearGradient(0f, 0f, 0f, t.toFloat(), shades, stops, Shader.TileMode.CLAMP); build(); invalidate() }
  private fun build() { if (height > 0 && bottom > 0) down.shader = LinearGradient(0f, height.toFloat(), 0f, (height - bottom).toFloat(), intArrayOf(0x66000000, 0xFF000000.toInt()), null, Shader.TileMode.CLAMP) }
  override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { super.onSizeChanged(w, h, ow, oh); build() }
  override fun dispatchDraw(c: Canvas) {
    if (top == 0) return super.dispatchDraw(c)
    val w = width.toFloat(); val s = c.saveLayer(0f, 0f, w, height.toFloat(), null); super.dispatchDraw(c)
    c.drawRect(0f, 0f, w, top.toFloat(), up); c.drawRect(0f, (height - bottom).toFloat(), w, height.toFloat(), down); c.restoreToCount(s)
  }
}

/** Poświata za listą w kolorach oglądanych właśnie miniatur. */
class Glow(context: Context) : View(context) {
  private var a = 0xFF3A3F58.toInt(); private var b = 0xFF2B3B40.toInt(); private val paint = Paint(); private var anim: ValueAnimator? = null
  var shift = 0f; set(v) { if (field != v) { field = v; translationY = -v * 0.25f; alpha = (1f - v / context.dpf(900f)).coerceIn(0.55f, 1f) } }
  fun paint(x: Int, y: Int) {
    if (look == AMOLED || (x == a && y == b)) return
    val a0 = a; val b0 = b; anim?.cancel()
    anim = ValueAnimator.ofFloat(0f, 1f).apply { duration = 900; interpolator = EASE; addUpdateListener { val t = it.animatedValue as Float; a = blend(a0, x, t); b = blend(b0, y, t); invalidate() }; start() }
  }
  override fun onDraw(c: Canvas) {
    if (look == AMOLED) return
    val w = width.toFloat(); val h = height.toFloat(); val p = if (look == COLOR) accent else a; val q = if (look == COLOR) blend(accent, BG, 0.4f) else b
    fun spot(x: Float, y: Float, r: Float, color: Int, s: Float) { paint.shader = RadialGradient(x, y, r, intArrayOf(alpha(color, s), alpha(color, s * 0.45f), alpha(color, 0f)), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP); c.drawRect(0f, 0f, w, h, paint) }
    spot(w * 0.12f, 0f, w * 0.95f, p, 0.62f); spot(w * 0.95f, h * 0.16f, w * 0.85f, q, 0.5f)
  }
}

/** Średni, lekko nasycony kolor obrazka. */
fun tone(b: Bitmap): Int {
  val s = Bitmap.createScaledBitmap(if (b.config == Bitmap.Config.HARDWARE) b.copy(Bitmap.Config.ARGB_8888, false) else b, 12, 8, true)
  var r = 0f; var g = 0f; var l = 0f; var sum = 0f; val hsv = FloatArray(3)
  for (y in 0 until 8) for (x in 0 until 12) { val c = s.getPixel(x, y); Color.colorToHSV(c, hsv); val k = 0.05f + hsv[1] * hsv[2]; r += Color.red(c) * k; g += Color.green(c) * k; l += Color.blue(c) * k; sum += k }
  Color.RGBToHSV((r / sum).toInt(), (g / sum).toInt(), (l / sum).toInt(), hsv); hsv[1] = (hsv[1] * 1.15f).coerceAtMost(0.75f); hsv[2] = hsv[2].coerceIn(0.35f, 0.7f)
  return Color.HSVToColor(hsv)
}

/** Dolny pasek. Podświetlenie jest kroplą szkła: jedzie za palcem na sprężynie i po drodze powiększa to, co pod nią. */
class NavBar(context: Context, private val items: List<Pair<String, Int>>, private val pick: (Int) -> Unit) : FrameLayout(context) {
  var tab = 0; private set
  var lens: Lens? = null
  private val icons = items.map { context.getDrawable(it.second)!!.mutate() }; private val paint = TextView(context).style(11f, TEXT, 1).paint; private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
  private val pad = context.dp(5); val cell get() = (width - 2f * pad) / items.size
  private var x = -1f; private var v = 0f; private var target = 0f; private var grow = 0f; private var dragging = false; private var last = 0L; private var running = false
  private var downX = 0f; private val slop = ViewConfiguration.get(context).scaledTouchSlop
  init { setWillNotDraw(false); items.forEachIndexed { i, it -> addView(View(context).apply { contentDescription = it.first; setOnClickListener { pick(i) } }) } }
  private fun centre(i: Int) = pad + cell * (i + 0.5f)
  fun select(i: Int) { tab = i; if (width > 0) { target = centre(i); run() } }
  override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
    for (i in 0 until childCount) getChildAt(i).layout((pad + cell * i).toInt(), 0, (pad + cell * (i + 1)).toInt(), b - t)
    if (changed || x < 0) { x = centre(tab); target = x; v = 0f }
  }
  override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
    if (e.actionMasked == MotionEvent.ACTION_DOWN) downX = e.x
    if (e.actionMasked == MotionEvent.ACTION_MOVE && !dragging && abs(e.x - downX) > slop) { dragging = true; parent.requestDisallowInterceptTouchEvent(true) }
    return dragging
  }
  override fun onTouchEvent(e: MotionEvent): Boolean {
    if (!dragging) return false
    target = e.x.coerceIn(centre(0), centre(items.size - 1))
    if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) {
      dragging = false; val i = ((target - pad) / cell).toInt().coerceIn(items.indices); target = centre(tab); if (e.actionMasked == MotionEvent.ACTION_UP && i != tab) pick(i)
    }
    run(); return true
  }
  private fun run() { if (!running) { running = true; last = SystemClock.uptimeMillis(); postOnAnimation(::frame) } }
  private fun frame() {
    val t = SystemClock.uptimeMillis(); var dt = ((t - last).coerceIn(1, 40)) / 1000f; last = t; val all = dt
    while (dt > 0) { val s = minOf(dt, 0.004f); v += ((target - x) * 430f - v * 31f) * s; x += v * s; dt -= s }
    val busy = dragging || abs(target - x) > 2 || abs(v) > 60
    grow += ((if (busy) 1f else 0f) - grow) * (1 - exp(-all * if (busy) 22f else 13f))
    if (dragging && grow > 0.98f && abs(target - x) < 0.5f && abs(v) < 5) { grow = 1f; running = false } // palec stoi: nic się nie zmienia
    if (!busy && grow < 0.02f) { grow = 0f; x = target; v = 0f; running = false }
    lens?.place(x, grow, (v / (cell * 9)).coerceIn(-1f, 1f)); invalidate()
    if (running) postOnAnimation(::frame)
  }
  override fun onDraw(c: Canvas) {
    val h = height.toFloat(); val r = (h - 2 * pad) / 2; val rest = if (lens?.works == true) 1 - grow else 1f
    fill.color = alpha(if (look == COLOR) accent else if (light) Color.BLACK else Color.WHITE, (if (look == COLOR) 0.9f else if (light) 0.1f else 0.17f) * rest)
    c.drawRoundRect(x - cell / 2, pad.toFloat(), x + cell / 2, h - pad, r, r, fill)
    val s = context.dp(23); val top = (h - s - context.dp(17)) / 2
    items.forEachIndexed { i, item ->
      val near = (1 - abs(centre(i) - x) / cell).coerceIn(0f, 1f); val m = centre(i); val color = if (look == COLOR) blend(TEXT, INK, near * rest) else TEXT
      icons[i].setTint(color); icons[i].alpha = (255 * mix(0.66f, 1f, near)).toInt()
      icons[i].setBounds((m - s / 2f).toInt(), top.toInt(), (m + s / 2f).toInt(), top.toInt() + s); icons[i].draw(c)
      paint.color = alpha(color, mix(0.62f, 1f, near)); paint.textAlign = Paint.Align.CENTER; c.drawText(item.first, m, top + s + context.dp(14), paint)
    }
  }
}

/** Soczewka nad paskiem, na podstawie NavLens z MeeTube (GPL-3.0). Rysuje się tylko w ruchu. */
class Lens(context: Context, private val bar: GlassView, private val nav: NavBar) : View(context) {
  val works get() = Build.VERSION.SDK_INT >= 33 && bar.isHardwareAccelerated
  private val node = if (Build.VERSION.SDK_INT >= 29) RenderNode("kino lens") else null
  private var rim: Drawable? = null; private val shape = Path(); private val clip = Path(); private var cx = 0f; private var zoom = 1f
  init { visibility = GONE }
  fun place(x: Float, grow: Float, speed: Float) {
    if (grow <= 0f || !works) { visibility = GONE; return }
    val w = (nav.cell + context.dp(26)).toInt(); val h = nav.height + context.dp(14)
    if (width != w || height != h) { layoutParams = layoutParams.apply { width = w; height = h }; layout(left, top, left + w, top + h) }
    visibility = VISIBLE; cx = x; zoom = mix(1f, 1.2f, grow); val fast = abs(speed)
    scaleX = mix(nav.cell / w, 1f, grow) * (1 + 0.24f * fast); scaleY = mix((nav.height - context.dp(10)).toFloat() / h, 1f, grow) * (1 - 0.1f * fast)
    alpha = (grow * 1.7f).coerceAtMost(1f); translationX = bar.x + x - left - w / 2f; translationY = bar.y + bar.height / 2f - top - h / 2f; invalidate()
  }
  override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
    val r = minOf(w, h) / 2f; shape.rewind(); shape.addRoundRect(0f, 0f, w.toFloat(), h.toFloat(), r, r, Path.Direction.CW); rim = GlassView.rim(r, context.dpf(1f)).apply { setBounds(0, 0, w, h) }
    if (Build.VERSION.SDK_INT >= 33 && w > 0 && h > 0) node!!.setRenderEffect(RenderEffect.createRuntimeShaderEffect(RuntimeShader(GlassView.REFRACTION_AGSL).apply {
      val bend = minOf(context.dpf(16f), 0.6f * r); setFloatUniform("size", w.toFloat(), h.toFloat()); setFloatUniform("radius", r); setFloatUniform("refractionHeight", bend)
      setFloatUniform("refractionAmount", -bend); setFloatUniform("depthEffect", 1f); setFloatUniform("chromaticAberration", 1f)
    }, "content"))
  }
  override fun onDraw(c: Canvas) {
    if (Build.VERSION.SDK_INT < 33 || !c.isHardwareAccelerated || node == null) return
    node.setPosition(0, 0, width, height); val k = node.beginRecording()
    k.translate(width / 2f, height / 2f); k.scale(zoom / scaleX, zoom / scaleY); k.translate(-cx, -bar.height / 2f)
    k.drawColor(BG); bar.drawPage(k)
    clip.rewind(); clip.addRoundRect(0f, 0f, bar.width.toFloat(), bar.height.toFloat(), bar.corner(), bar.corner(), Path.Direction.CW); k.clipPath(clip)
    bar.frostAlpha = 150; bar.draw(k); bar.frostAlpha = 255; node.endRecording()
    c.save(); c.clipPath(shape); c.drawRenderNode(node); c.drawColor(0x1AFFFFFF); c.restore(); rim?.draw(c)
  }
}

/** Rozmyte zdjęcie ekranu spod panelu. Panel jest osobnym oknem, więc nie widzi strony na żywo. */
object Frost {
  fun take(app: Activity, done: (Bitmap?) -> Unit) {
    val v = app.window.peekDecorView()
    if (look == AMOLED || v == null || v.width == 0) return done(null)
    val b = Bitmap.createBitmap(maxOf(1, v.width / 10), maxOf(1, v.height / 10), Bitmap.Config.ARGB_8888); var called = false
    val ui = Handler(Looper.getMainLooper()); fun end(x: Bitmap?) { if (!called) { called = true; done(x) } }
    ui.postDelayed({ end(null) }, 160)
    try { PixelCopy.request(app.window, b, { r -> end(if (r == PixelCopy.SUCCESS) b.also { repeat(3) { _ -> blur(b, 3) } } else null) }, ui) } catch (e: IllegalArgumentException) { end(null) }
  }
  private fun blur(b: Bitmap, r: Int) {
    val w = b.width; val h = b.height; val a = IntArray(w * h); b.getPixels(a, 0, w, 0, 0, w, h); val o = IntArray(w * h)
    fun pass(from: IntArray, to: IntArray, n: Int, m: Int, step: Int, line: Int) { for (j in 0 until m) { var cr = 0; var cg = 0; var cb = 0
      fun px(i: Int) = from[j * line + i.coerceIn(0, n - 1) * step]
      for (i in -r..r) { val p = px(i); cr += p shr 16 and 255; cg += p shr 8 and 255; cb += p and 255 }
      val d = 2 * r + 1; for (i in 0 until n) { to[j * line + i * step] = Color.rgb(cr / d, cg / d, cb / d); val x = px(i + r + 1); val y = px(i - r)
        cr += (x shr 16 and 255) - (y shr 16 and 255); cg += (x shr 8 and 255) - (y shr 8 and 255); cb += (x and 255) - (y and 255) } } }
    pass(a, o, w, h, 1, w); pass(o, a, h, w, w, 1); b.setPixels(a, 0, w, 0, 0, w, h)
  }
}

/** Tło panelu: rozmyty ekran, który stoi w miejscu, gdy panel się przesuwa. */
class Pane(private val view: View, private val page: Bitmap?, private val corner: Float) : Drawable() {
  private val d = view.resources.displayMetrics.density; private val rim = GlassView.rim(corner, d); private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
  private val shader = page?.let { BitmapShader(it, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }; private val m = Matrix(); private val at = IntArray(2)
  override fun draw(c: Canvas) {
    val b = RectF(bounds)
    if (shader != null && page != null) { view.getLocationOnScreen(at); m.setScale(10f, 10f); m.postTranslate(-at[0].toFloat(), -at[1].toFloat()); shader.setLocalMatrix(m); paint.shader = shader; paint.color = Color.WHITE; c.drawRoundRect(b, corner, corner, paint); paint.shader = null }
    paint.color = if (look == AMOLED) Color.BLACK else if (light) (if (page != null) 0xC7F6F6F9.toInt() else 0xFAF4F4F7.toInt()) else if (page != null) 0x9E141419.toInt() else 0xFA17171C.toInt(); c.drawRoundRect(b, corner, corner, paint)
    if (look != AMOLED) { paint.color = Color.WHITE; paint.shader = LinearGradient(0f, 0f, 0f, 90 * d, 0x1CFFFFFF, 0, Shader.TileMode.CLAMP); c.drawRoundRect(b, corner, corner, paint); paint.shader = null }
    rim.bounds = bounds; rim.draw(c); paint.style = Paint.Style.STROKE; paint.strokeWidth = d; paint.color = if (light) 0x1F000000 else 0x1FFFFFFF; b.inset(d / 2, d / 2); c.drawRoundRect(b, corner, corner, paint); paint.style = Paint.Style.FILL
  }
  override fun getOutline(o: Outline) = o.setRoundRect(bounds, corner)
  override fun setAlpha(a: Int) {}
  override fun setColorFilter(f: ColorFilter?) {}
  @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** Światło filmu wokół kadru: malutka kopia klatki, rozciągnięta i rozmyta. */
class Ambient(context: Context) : View(context) {
  private var old: Bitmap? = null; private var now: Bitmap? = null; private var t = 1f; private var anim: ValueAnimator? = null
  private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
  init { if (Build.VERSION.SDK_INT >= 31) setRenderEffect(RenderEffect.createBlurEffect(context.dpf(38f), context.dpf(38f), Shader.TileMode.CLAMP)) }
  fun feed(v: TextureView) {
    if (!v.isAvailable) return
    val b = v.getBitmap(16, 9) ?: return; old = now; now = b; anim?.cancel()
    anim = ValueAnimator.ofFloat(0f, 1f).apply { duration = 1000; addUpdateListener { t = it.animatedValue as Float; invalidate() }; start() }
  }
  fun clear() { old = null; now = null; invalidate() }
  override fun onDraw(c: Canvas) {
    val to = RectF(-width * 0.1f, -height * 0.05f, width * 1.1f, height * 1.05f)
    old?.let { paint.alpha = 255; c.drawBitmap(it, null, to, paint) }; now?.let { paint.alpha = (255 * t).toInt(); c.drawBitmap(it, null, to, paint) }
    c.drawColor(0x8C000000.toInt())
  }
}

/** Ikona pobierania z pierścieniem postępu. */
class Ring(context: Context) : View(context) {
  var percent = 0; set(v) { field = v; contentDescription = "Pobieranie $v%"; invalidate() }
  private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }; private val icon = context.getDrawable(R.drawable.i_download)!!.mutate()
  init { press(this) }
  override fun onDraw(c: Canvas) {
    val m = context.dpf(6f); paint.strokeWidth = context.dpf(2.5f); val r = RectF(m, m, width - m, height - m); paint.color = alpha(TEXT, 0.18f); c.drawOval(r, paint)
    paint.color = accent; c.drawArc(r, -90f, 3.6f * percent.coerceAtLeast(2), false, paint)
    val s = context.dp(18); icon.setTint(TEXT); icon.setBounds((width - s) / 2, (height - s) / 2, (width + s) / 2, (height + s) / 2); icon.draw(c)
  }
}
