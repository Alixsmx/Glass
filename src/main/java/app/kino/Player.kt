package app.kino

import android.animation.ValueAnimator
import android.app.PictureInPictureParams
import android.graphics.*
import android.media.AudioManager
import android.net.Uri
import android.os.SystemClock
import android.util.Rational
import android.view.*
import android.view.animation.OvershootInterpolator
import android.widget.*
import androidx.media3.common.*
import androidx.media3.common.text.Cue
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import kotlin.concurrent.thread
import kotlin.math.abs

/** Odtwarzacz: pełny ekran, ruchome okienko i obraz w obrazie. */
@UnstableApi
class Player(private val app: Main) {
  val exo: ExoPlayer = ExoPlayer.Builder(app).setAudioAttributes(AudioAttributes.DEFAULT, true).setHandleAudioBecomingNoisy(true).build()
  var current: Video? = null; private set
  var mini = false; private set
  var speed = SPEEDS[app.opt("speed", 2)]
  val full get() = current != null && !mini
  private var queue = listOf<Video>(); private var chain = false
  private var locked = false; private var shown = true; private var zoom = false
  private var sleepAt = 0L; private var lastSave = 0L

  private val video = app.layoutInflater.inflate(R.layout.video, null) as PlayerView
  private val stage = GlassSource(app); private val ambient = Ambient(app); private var film: Film? = null; private var lit = 0L
  private val chrome = FrameLayout(app); private val shade = View(app)
  private val title = app.label("", 16f, WHITE, 1)
  private val heart = app.filmIcon(R.drawable.i_heart, "Ulubione") { current?.let { app.toggle(FAV, it) } }
  private val top = LinearLayout(app); private val bottom = LinearLayout(app)
  private val prev = app.filmIcon(R.drawable.i_prev, "Poprzedni", 12) { step(-1) }
  private val next = app.filmIcon(R.drawable.i_next, "Następny", 12) { step(1) }
  private val play = PlayButton(app).apply { setOnClickListener { playPause() } }
  private val now = app.label("0:00", 12.5f, WHITE, 1); private val all = app.label("0:00", 12.5f, WHITE, 1)
  private val rate = app.label("1×", 14f, WHITE, 1)
  private val moon = app.filmIcon(R.drawable.i_moon, "Wyłącznik czasowy") { sleepTimer() }
  private val badge = app.label("", 14f, WHITE, 1)
  private val miniPlay = PlayButton(app, false).apply { setOnClickListener { playPause() } }
  private val miniBar = FrameLayout(app)
  private val seek = Seek(app) { p, done ->
    // Przy filmach z telefonu klatkę pokazuje podgląd, więc główny obraz skacze dopiero po puszczeniu palca.
    if (done || !peek.works) { exo.setSeekParameters(if (done) SeekParameters.EXACT else SeekParameters.CLOSEST_SYNC); exo.seekTo(p) }
    now.text = clock(p); wake(); if (done) peek.hide() else peek()
  }
  private val peek = Peek(app)
  private fun peek() {
    val part = seek.value / seek.max.coerceAtLeast(1).toFloat(); peek.show(seek.value); val panel = bottom.getChildAt(0)
    val w = peek.view.layoutParams.width; peek.view.translationX = (bottom.left + panel.left + seek.left + seek.width * part - w / 2f + app.dp(6)).coerceIn(app.dp(12).toFloat(), (view.width - w - app.dp(12)).coerceAtLeast(app.dp(12)).toFloat())
    peek.view.translationY = (bottom.top + panel.top - peek.view.layoutParams.height - app.dp(10)).toFloat()
  }
  private val line = object : View(app) {
    val paint = Paint()
    override fun onDraw(c: Canvas) { if (seek.max > 0) { paint.color = shine; c.drawRect(0f, 0f, width * (seek.value / seek.max.toFloat()), height.toFloat(), paint) } }
  }
  val view = FrameLayout(app)
  private var corner = 0f; private var anim: ValueAnimator? = null
  private var miniArea = 1f; private var miniLeft = false; private var miniY = 1f
  private val hide = Runnable { if (exo.isPlaying && !seek.held) controls(false) }
  private val hideBadge = Runnable { fade(badge, false) }

  init {
    view.setBackgroundColor(Color.BLACK); view.visibility = View.GONE; view.clipToOutline = true
    view.outlineProvider = object : ViewOutlineProvider() { override fun getOutline(v: View, o: Outline) = o.setRoundRect(0, 0, v.width, v.height, corner) }
    stage.setBackgroundColor(Color.BLACK); stage.addView(ambient, -1, -1); video.player = exo; stage.addView(video, -1, -1); view.addView(stage, -1, -1)

    shade.setBackgroundColor(0x3D000000); chrome.addView(shade, -1, -1)
    top.apply {
      gravity = Gravity.CENTER_VERTICAL
      addView(app.filmGlass(stage, 23f, app.filmIcon(R.drawable.i_down, "Zwiń do okienka") { minimize() }), app.dp(46), app.dp(46))
      addView(title, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = app.dp(12); marginEnd = app.dp(12) })
      addView(app.filmGlass(stage, 23f, LinearLayout(app).apply { addView(heart, app.dp(46), app.dp(46)); addView(app.filmIcon(R.drawable.i_more, "Więcej") { more() }, app.dp(46), app.dp(46)) }), -2, app.dp(46))
    }
    rate.gravity = Gravity.CENTER; rate.contentDescription = "Prędkość"; press(rate)
    rate.setOnClickListener { app.sheet("Prędkość") { chips(SPEEDS.map { speedName(it) }, SPEEDS.indexOf(speed)) { speed = SPEEDS[it]; remember(0, speed); exo.setPlaybackSpeed(speed); rate.text = speedName(speed) } } }
    val tools = LinearLayout(app).apply {
      listOf(rate, app.filmIcon(R.drawable.i_fit, "Kadr", 12) { crop(!zoom) }, app.filmIcon(R.drawable.i_lock, "Zablokuj ekran", 12) { locked = true; controls(false); app.notice("Zablokowano. Przytrzymaj ekran, aby odblokować") },
        moon, app.filmIcon(R.drawable.i_pip, "Obraz w obrazie", 12) { pip() }, app.filmIcon(R.drawable.i_rotate, "Obróć", 12) {
          app.requestedOrientation = if (app.resources.configuration.orientation == 1) 6 else 1
        }).forEach { addView(it, LinearLayout.LayoutParams(0, app.dp(46), 1f)) }
    }
    bottom.apply {
      orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
      addView(app.filmGlass(stage, 28f, LinearLayout(app).apply {
        orientation = LinearLayout.VERTICAL; setPadding(app.dp(6), app.dp(6), app.dp(6), app.dp(4))
        addView(LinearLayout(app).apply {
          gravity = Gravity.CENTER_VERTICAL
          addView(now, app.dp(58), -2); addView(seek, LinearLayout.LayoutParams(0, app.dp(40), 1f)); addView(all, app.dp(58), -2)
          now.gravity = Gravity.CENTER; all.gravity = Gravity.CENTER; all.setTextColor(0xCCFFFFFF.toInt())
        }, -1, -2)
        addView(tools, -1, -2)
      }), LinearLayout.LayoutParams(-1, -2))
    }
    chrome.addView(top, box(-1, -2, Gravity.TOP)); chrome.addView(bottom, box(-1, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
    chrome.addView(LinearLayout(app).apply {
      gravity = Gravity.CENTER; addView(app.filmGlass(stage, 27f, prev), app.dp(54), app.dp(54))
      addView(if (look == COLOR) play else app.filmGlass(stage, 39f, play.apply { layoutParams = FrameLayout.LayoutParams(-1, -1) }), LinearLayout.LayoutParams(app.dp(78), app.dp(78)).apply { marginStart = app.dp(24); marginEnd = app.dp(24) })
      addView(app.filmGlass(stage, 27f, next), app.dp(54), app.dp(54))
    }, box(-2, -2, Gravity.CENTER))
    chrome.addView(peek.view, box(app.dp(168), app.dp(120))); view.addView(chrome, -1, -1)

    badge.apply { background = round(0xB3000000.toInt(), app.dpf(18f)); setPadding(app.dp(14), app.dp(9), app.dp(14), app.dp(9)); compoundDrawablePadding = app.dp(8); visibility = View.GONE }
    view.addView(badge, box(-2, -2, Gravity.CENTER_HORIZONTAL, 0, app.dp(96)))
    miniBar.apply {
      visibility = View.GONE
      addView(View(app).apply { background = fadeOut(Color.BLACK, true, 0.6f) }, box(-1, app.dp(64), Gravity.TOP))
      addView(miniPlay, box(app.dp(40), app.dp(40), Gravity.TOP or Gravity.START, app.dp(2), app.dp(2)))
      addView(app.filmIcon(R.drawable.i_close, "Zamknij") { close() }, box(app.dp(40), app.dp(40), Gravity.TOP or Gravity.END, 0, app.dp(2), app.dp(2)))
      addView(line, box(-1, app.dp(3), Gravity.BOTTOM))
    }
    view.addView(miniBar, -1, -1); gestures()

    exo.addListener(object : androidx.media3.common.Player.Listener {
      override fun onPlaybackStateChanged(state: Int) {
        play.busy = state == ExoPlayer.STATE_BUFFERING; miniPlay.busy = play.busy
        if (state == ExoPlayer.STATE_ENDED) { savePosition(); if (exo.repeatMode == ExoPlayer.REPEAT_MODE_OFF && (chain || app.opt("next") == 1)) { step(1); if (full) flash(R.drawable.i_next, title.text.toString()) } else if (full) controls(true) }
      }
      override fun onIsPlayingChanged(on: Boolean) { play.set(on); miniPlay.set(on); view.keepScreenOn = on; wake(); if (on) runCatching { app.startService(android.content.Intent(app, Play::class.java)) } }
      override fun onTracksChanged(t: Tracks) { if (!subbed && !t.isEmpty && current != null) { subbed = true; subtitles(false) } }
      override fun onVideoSizeChanged(size: VideoSize) { if (mini) settle(true) }
      override fun onPlayerError(error: PlaybackException) {
        app.notice(if (error.errorCode in 2000..2999) (if ((current?.size ?: 0) < 0) "Brak połączenia z tym filmem" else "Nie można otworzyć tego pliku") else "Tego formatu nie da się odtworzyć")
      }
    })
    video.subtitleView?.apply {
      setApplyEmbeddedStyles(false); setStyle(CaptionStyleCompat(WHITE, 0, 0, CaptionStyleCompat.EDGE_TYPE_OUTLINE, Color.BLACK, app.label("", 1f, WHITE, 1).typeface))
      (parent as View).addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> post { fitSubs() } }
    }
    Play.attach(app, exo, ::step); tick(); spin()
  }

  // ---- otwieranie ----
  fun open(v: Video, list: List<Video> = queue, play: Boolean = false) {
    savePosition(); film = null; current = v; queue = list; chain = play
    exo.setMediaItem(MediaItem.Builder().setUri(v.uri).setMediaMetadata(MediaMetadata.Builder().setTitle(if (v.hidden) "Film prywatny" else v.title).setArtworkUri(v.uri.takeIf { !v.hidden }).build()).build()); start(v)
  }
  fun open(f: Film, c: Choice? = f.best, at: Long = -1) {
    if (c == null) return
    savePosition(); film = f; val v = Video(Uri.parse(f.page), f.name, -1); current = v; queue = emptyList(); chain = false
    fun source(url: String): androidx.media3.exoplayer.source.MediaSource {
      val headers = HashMap(c.headers); android.webkit.CookieManager.getInstance().getCookie(url)?.let { headers["Cookie"] = it }
      val http = DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true).setDefaultRequestProperties(headers); c.headers["User-Agent"]?.let { http.setUserAgent(it) }
      return DefaultMediaSourceFactory(http).createMediaSource(MediaItem.Builder().setUri(url).setMediaMetadata(MediaMetadata.Builder().setTitle(f.name).build()).setMimeType(if (c.hls) MimeTypes.APPLICATION_M3U8 else null).build())
    }
    exo.setMediaSource(if (c.audio == null) source(c.url) else MergingMediaSource(source(c.url), source(c.audio))); picked = c
    start(v, at)
  }
  private var picked: Choice? = null
  private fun start(v: Video, at: Long = -1) {
    ambient.clear(); subs = null; subbed = false; draw(emptyList()); exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon().clearOverrides().build()
    if (at >= 0) exo.seekTo(at) else if (app.opt("resume", 1) == 1) exo.seekTo(app.prefs.getLong("p:${v.uri}", 0))
    if (v.size >= 0 && !v.hidden) app.prefs.edit().putString("last", v.uri.toString()).apply()
    exo.repeatMode = if (app.opt("loop") == 1) ExoPlayer.REPEAT_MODE_ONE else ExoPlayer.REPEAT_MODE_OFF
    peek.open(v.uri.takeIf { v.size >= 0 }); restore(v); exo.setPlaybackSpeed(speed); exo.prepare(); exo.play()
    title.text = v.title; rate.text = speedName(speed); locked = false
    val i = queue.indexOf(v); prev.alpha = if (i > 0) 1f else 0.3f; next.alpha = if (i >= 0 && i < queue.size - 1) 1f else 0.3f
    refresh()
    val fresh = view.visibility != View.VISIBLE || view.alpha < 1f; val wasMini = mini
    view.animate().cancel(); view.visibility = View.VISIBLE; mini = false; miniBar.visibility = View.GONE
    if (fresh) {
      fill(); view.alpha = 0f; view.translationY = app.dp(90).toFloat()
      view.animate().alpha(1f).translationY(0f).setInterpolator(EASE).setDuration(320).start()
    } else if (wasMini) expand()
    controls(true)
  }
  /** Po wyjściu z aplikacji zostaje sam dźwięk, bez dekodowania obrazu. */
  fun background(on: Boolean) { exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, on).build() }

  // ---- ustawienia osobno dla każdego filmu ----
  /** 0 prędkość, 1 kadr, 2 jasność, 3 głośność; -1 oznacza brak zmian. */
  private fun own(v: Video?) = v?.takeIf { it.size >= 0 && app.opt("each", 1) == 1 }?.let { app.prefs.getString("f:${it.uri}", null) }?.split(';')?.mapNotNull { it.toFloatOrNull() }?.takeIf { it.size == 4 } ?: List(4) { -1f }
  private fun remember(i: Int, value: Float) { val v = current ?: return
    if (v.size >= 0 && app.opt("each", 1) == 1) app.prefs.edit().putString("f:${v.uri}", own(v).toMutableList().also { it[i] = value }.joinToString(";")).apply() }
  private fun bright(l: Float) { app.window.attributes = app.window.attributes.apply { screenBrightness = l } }
  private fun restore(v: Video) {
    val o = own(v); if (v.size >= 0 && app.opt("each", 1) == 1) speed = if (o[0] > 0) o[0] else SPEEDS[app.opt("speed", 2)]
    crop(o[1] == 1f, false); if (app.opt("each", 1) == 1) bright(o[2])
    if (o[3] >= 0) app.getSystemService(AudioManager::class.java).run { setStreamVolume(3, Math.round(o[3] * getStreamMaxVolume(3)), 0) }
  }
  private fun step(n: Int) {
    val i = queue.indexOf(current); if (i < 0) return
    queue.getOrNull(i + n)?.let { val small = mini; open(it, queue, chain); if (small) minimize(false) }
  }
  private fun playPause() {
    if (exo.isPlaying) exo.pause() else {
      if (exo.playbackState == ExoPlayer.STATE_ENDED) exo.seekTo(0)
      if (exo.playbackState == ExoPlayer.STATE_IDLE) exo.prepare()
      exo.play()
    }
  }
  fun refresh() {
    val on = current?.let { it.uri.toString() in app.items(FAV) } == true
    heart.setImageResource(if (on) R.drawable.i_heart_on else R.drawable.i_heart); heart.setColorFilter(if (on) shine else WHITE)
    moon.setColorFilter(if (sleepAt > 0) shine else WHITE); play.invalidate(); seek.invalidate()
  }
  fun bounce() = heart.animate().scaleX(1.35f).scaleY(1.35f).setDuration(120).withEndAction {
    heart.animate().scaleX(1f).scaleY(1f).setInterpolator(OvershootInterpolator(3f)).setDuration(220).start() }.start()
  fun savePosition() {
    val v = current ?: return; val d = exo.duration; if (watched > 0) { Stats.add(app.prefs, v.uri.toString().takeIf { v.size >= 0 }, watched); watched = 0 }
    if (d <= 0) return // nieznany czas: nie kasuj zapamiętanego miejsca
    app.prefs.edit().putLong("p:${v.uri}", if (d - exo.currentPosition < 5000) 0 else exo.currentPosition).apply()
  }
  private var released = false
  private var watched = 0L; private var before = 0L
  private fun tick() {
    if (released) return
    val real = SystemClock.elapsedRealtime(); if (exo.isPlaying && before > 0) watched += (real - before).coerceAtMost(1000); before = real
    if (current != null) {
      val t = System.currentTimeMillis()
      seek.show(exo.currentPosition, exo.duration.coerceAtLeast(0), exo.bufferedPosition)
      if (!seek.held) now.text = clock(exo.currentPosition)
      all.text = clock(exo.duration.coerceAtLeast(0)); if (mini) line.invalidate()
      if (exo.isPlaying && t - lastSave > 5000) { lastSave = t; savePosition() }
      val light = full && exo.isPlaying && look != AMOLED && !zoom && !app.isInPictureInPictureMode && app.resources.configuration.orientation == 1
      if (light && SystemClock.uptimeMillis() - lit > 1000) { lit = SystemClock.uptimeMillis(); (video.videoSurfaceView as? TextureView)?.let { ambient.feed(it) } }
      if (sleepAt in 1..t) { sleepAt = 0; exo.pause(); refresh(); app.notice("Wyłącznik czasowy zatrzymał film") }
    }
    view.postDelayed(::tick, 250)
  }

  // ---- napisy ----
  private var subs: List<CuesWithTiming>? = null; private var drawn = emptyList<Cue>(); private var subbed = false
  private fun draw(list: List<Cue>) { if (list != drawn) { drawn = list; video.subtitleView?.setCues(list) } }
  private fun spin() { if (released) return; subs?.let { draw(Subs.at(it, exo.currentPosition * 1000)) }; view.postDelayed(::spin, 100) }
  /** Rozmiar zależy od obrazu, a nie ekranu. Napisy omijają pasek sterowania i nie wychodzą poza ekran w trybie „Wypełnij”. */
  private fun fitSubs() {
    val s = video.subtitleView ?: return; val p = s.parent as View; val x = ((p.width - video.width) / 2).coerceAtLeast(0); val y = ((p.height - video.height) / 2).coerceAtLeast(0)
    val w = p.width - 2 * x; val h = p.height - 2 * y; if (w <= 0 || h <= 0) return
    s.setPadding(x, y, x, y); s.setFixedTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, minOf(w * 0.05f, h * 0.068f))
    val panel = bottom.getChildAt(0); val over = if (shown && full && !app.isInPictureInPictureMode && panel.height > 0) p.top + p.height - y - (bottom.top + panel.top) else 0
    s.animate().translationY(-over.coerceIn(0, h / 2).toFloat()).setInterpolator(EASE).setDuration(200).start()
  }
  private fun lang(g: Tracks.Group) = g.getTrackFormat(0).language?.substringBefore('-') ?: ""
  private fun textTrack(g: Tracks.Group?) { exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_TEXT).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, g == null).apply { if (g != null) addOverride(TrackSelectionOverride(g.mediaTrackGroup, 0)) }.build() }
  /** Włącza wybrany język: najpierw plik dodany do filmu, potem ścieżka w filmie, na końcu sieć. */
  fun subtitles(tell: Boolean) {
    val v = current ?: return; val f = film; val n = app.opt("sub"); subs = null; draw(emptyList()); textTrack(null); if (n == 0) return
    val lang = Subs.LANGS[n - 1]; val key = v.uri.toString(); val inside = tracks(C.TRACK_TYPE_TEXT).firstOrNull { lang(it) == lang }
    if (inside != null && !Subs.has(app, key, lang)) { textTrack(inside); return }
    if (tell && f != null && f.subs.isNotEmpty()) app.notice("Szukam napisów", true)
    thread {
      val text = Subs.saved(app, key, lang) ?: f?.let { Subs.fetch(it, lang) }; val list = text?.let { Subs.parse(it) }?.takeIf { it.isNotEmpty() }
      app.runOnUiThread { if (!released && current?.uri == v.uri && app.opt("sub") == n) { subs = list
        if (tell) { if (list == null) app.notice("Nie ma tu napisów w tym języku. Możesz dodać je z pliku") else app.notice("Napisy włączone") } } }
    }
  }
  private fun subSheet(v: Video) = app.sheet("Napisy") {
    chips(Subs.NAMES, app.opt("sub"), 3) { app.prefs.edit().putInt("sub", it).apply(); subtitles(true) }
    val list = tracks(C.TRACK_TYPE_TEXT); val has = (Subs.LANGS.filter { l -> list.any { lang(it) == l } || film?.subs?.containsKey(l) == true || Subs.has(app, v.uri.toString(), l) }).map { Subs.name(it) }
    note(if (has.isEmpty()) "W tym filmie nie ma zapisanych napisów. Dodaj plik, a język rozpozna się sam." else "Dostępne teraz: ${has.joinToString()}.")
    row(R.drawable.i_plus, "Dodaj z pliku", "SRT, VTT, ASS") { it.close(); app.pickSubs(v) }
    if (list.any { lang(it) !in Subs.LANGS }) row(R.drawable.i_text, "Inne z tego filmu") { it.close(); subs = null; draw(emptyList()); choose("Napisy", C.TRACK_TYPE_TEXT, list) }
  }

  // ---- wygląd ----
  private fun wake() { view.removeCallbacks(hide); view.postDelayed(hide, 3200) }
  fun controls(on: Boolean) {
    shown = on && !locked; fade(chrome, shown && !mini && !app.isInPictureInPictureMode); app.bars(); fitSubs(); if (shown) wake()
  }
  /** Czy schować paski systemowe. */
  val immersive get() = full && (!shown || app.resources.configuration.orientation == 2)
  fun insets(l: Int, t: Int, r: Int, b: Int) {
    val s = app.dp(12)
    top.setPadding(l + s, t + app.dp(8), r + s, 0); bottom.setPadding(l + s, 0, r + s, b + app.dp(10))
    bottom.layoutParams = (bottom.layoutParams as FrameLayout.LayoutParams).apply { width = minOf(root.width.takeIf { it > 0 } ?: Int.MAX_VALUE, app.dp(560)).let { if (root.width in 1..app.dp(560)) -1 else it.takeIf { w -> w < Int.MAX_VALUE } ?: -1 } }
    if (mini) settle(false)
  }
  private fun crop(on: Boolean, tell: Boolean = true) {
    zoom = on; video.resizeMode = if (on) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
    if (tell) remember(1, if (on) 1f else 0f)
    if (tell) flash(R.drawable.i_fit, if (on) "Wypełnij" else "Cały kadr")
  }
  private fun flash(icon: Int, text: String, side: Int = 0, stay: Boolean = false) {
    badge.text = text
    badge.setCompoundDrawables(app.getDrawable(icon)!!.apply { setBounds(0, 0, app.dp(18), app.dp(18)) }, null, null, null)
    (badge.layoutParams as FrameLayout.LayoutParams).apply {
      gravity = if (side == 0) Gravity.CENTER_HORIZONTAL else Gravity.CENTER_VERTICAL or if (side < 0) Gravity.LEFT else Gravity.RIGHT
      setMargins(app.dp(40), if (side == 0) app.dp(96) else 0, app.dp(40), 0)
    }
    badge.requestLayout(); if (badge.visibility != View.VISIBLE || badge.alpha < 1f) fade(badge, true)
    badge.removeCallbacks(hideBadge); if (!stay) badge.postDelayed(hideBadge, 700)
  }

  // ---- okienko ----
  private val root get() = view.parent as? View ?: view
  private fun fill() { anim?.cancel(); corner = 0f; view.elevation = 0f; view.translationX = 0f; view.translationY = 0f; size(-1, -1) }
  private fun size(w: Int, h: Int) { view.layoutParams = view.layoutParams.apply { width = w; height = h }; view.invalidateOutline() }
  private fun glide(x: Float, y: Float, w: Int, h: Int, r: Float, time: Long = 300, end: () -> Unit = {}) {
    anim?.cancel(); view.animate().cancel(); view.alpha = 1f
    val x0 = view.translationX; val y0 = view.translationY; val w0 = view.width.toFloat(); val h0 = view.height.toFloat(); val r0 = corner
    var stopped = false
    anim = ValueAnimator.ofFloat(0f, 1f).apply {
      duration = time; interpolator = EASE
      addUpdateListener { val t = it.animatedValue as Float
        view.translationX = mix(x0, x, t); view.translationY = mix(y0, y, t); corner = mix(r0, r, t)
        if (w0.toInt() != w || h0.toInt() != h) size(mix(w0, w.toFloat(), t).toInt(), mix(h0, h.toFloat(), t).toInt()) else view.invalidateOutline() }
      addListener(object : android.animation.AnimatorListenerAdapter() {
        override fun onAnimationCancel(a: android.animation.Animator) { stopped = true }
        override fun onAnimationEnd(a: android.animation.Animator) { if (!stopped) end() }
      })
      start()
    }
  }
  private fun miniSize(): Pair<Int, Int> {
    val s = exo.videoSize; val ratio = (if (s.width > 0 && s.height > 0) s.width * s.pixelWidthHeightRatio / s.height else 16 / 9f).coerceIn(0.5f, 2.2f)
    val side = minOf(root.width, root.height); var w = side * 0.56f * miniArea * if (ratio < 1) 0.62f else 1f
    w = w.coerceIn(app.dp(120).toFloat(), side - app.dp(24).toFloat()); var h = w / ratio
    val most = root.height * 0.6f; if (h > most) { h = most; w = h * ratio }
    return w.toInt() to h.toInt()
  }
  /** Przyciąga okienko do bliższej krawędzi, zachowując wysokość, na której je zostawiono. */
  private fun settle(animate: Boolean) {
    val (w, h) = miniSize(); val m = app.dp(12); val i = app.edges
    val low = i[1] + m; val high = (root.height - i[3] - app.dp(92) - h).coerceAtLeast(low)
    val x = if (miniLeft) i[0] + m else root.width - i[2] - m - w; val y = mix(low.toFloat(), high.toFloat(), miniY)
    if (animate) glide(x.toFloat(), y, w, h, app.dpf(16f))
    else { anim?.cancel(); view.translationX = x.toFloat(); view.translationY = y; corner = app.dpf(16f); size(w, h) }
  }
  fun minimize(animate: Boolean = true) {
    if (current == null) return
    mini = true; locked = false; controls(false); view.elevation = app.dpf(14f); fade(miniBar, true); app.requestedOrientation = -1; settle(animate); app.refresh()
  }
  private fun expand() {
    mini = false; view.elevation = 0f; fade(miniBar, false)
    glide(0f, 0f, root.width, root.height, 0f) { fill() }; controls(true)
  }
  fun close() {
    savePosition(); current = null; film = null; mini = false; bright(-1f); peek.open(null); locked = false; sleepAt = 0; exo.pause(); app.bars(); app.requestedOrientation = -1; app.refresh()
    view.animate().alpha(0f).setInterpolator(EASE).setDuration(200).withEndAction { exo.stop(); exo.clearMediaItems(); app.stopService(android.content.Intent(app, Play::class.java)); view.visibility = View.GONE; miniBar.visibility = View.GONE; fill() }.start()
  }

  // ---- gesty ----
  private fun gestures() {
    val audio = app.getSystemService(AudioManager::class.java)
    var held = false; var volume = 0f; var light = 0.5f; var mode = 0 // 1 jasność, 2 głośność, 3 zwijanie
    var dx = 0f; var dy = 0f; var dragged = false; var scaled = false; var pinch = 1f
    val taps = GestureDetector(app, object : GestureDetector.SimpleOnGestureListener() {
      override fun onDown(e: MotionEvent): Boolean {
        volume = audio.getStreamVolume(3) / audio.getStreamMaxVolume(3).toFloat(); light = app.window.attributes.screenBrightness.takeIf { it >= 0 } ?: 0.5f; mode = 0
        return true
      }
      override fun onSingleTapConfirmed(e: MotionEvent): Boolean { if (mini) expand() else if (!locked) controls(!shown); return true }
      override fun onDoubleTap(e: MotionEvent): Boolean {
        if (mini || locked) return true
        if (abs(e.x - view.width / 2) < view.width / 8) { playPause(); return true }
        val jump = SKIPS[app.opt("skip", 1)]; val back = e.x < view.width / 2
        exo.setSeekParameters(SeekParameters.EXACT); exo.seekTo((exo.currentPosition + if (back) -jump * 1000L else jump * 1000L).coerceAtLeast(0))
        flash(R.drawable.i_skip, if (back) "−$jump s" else "+$jump s", if (back) -1 else 1); return true
      }
      override fun onLongPress(e: MotionEvent) {
        if (mini || scaled) return
        if (locked) { locked = false; controls(true); app.notice("Odblokowano"); return }
        val h = HOLDS[app.opt("hold", 1)]; held = true; exo.setPlaybackSpeed(h); flash(R.drawable.i_speed, speedName(h), stay = true)
      }
      override fun onScroll(a: MotionEvent?, b: MotionEvent, x: Float, y: Float): Boolean {
        if (a == null || mini || locked || held || scaled || b.pointerCount > 1) return false
        if (mode == 0) {
          if (abs(b.y - a.y) < abs(b.x - a.x) || a.y < app.dp(48)) return false
          mode = if (a.x > view.width * 0.35f && a.x < view.width * 0.65f) 3 else if (app.opt("swipe", 1) == 0) return false else if (a.x < view.width / 2) 1 else 2
        }
        val move = (a.y - b.y) / view.height * 1.4f
        if (mode == 1) { val l = (light + move).coerceIn(0.01f, 1f); bright(l); flash(R.drawable.i_sun, "${(l * 100).toInt()}%") }
        if (mode == 2) { val l = (volume + move).coerceIn(0f, 1f); audio.setStreamVolume(3, Math.round(l * audio.getStreamMaxVolume(3)), 0); flash(R.drawable.i_volume, "${(l * 100).toInt()}%") }
        if (mode == 3) view.translationY = (b.rawY - a.rawY).coerceAtLeast(0f) * 0.5f
        return true
      }
    })
    val zoomer = ScaleGestureDetector(app, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
      override fun onScaleBegin(d: ScaleGestureDetector): Boolean { scaled = true; pinch = 1f; return !locked }
      override fun onScale(d: ScaleGestureDetector): Boolean {
        pinch *= d.scaleFactor
        if (mini) {
          val (w0, h0) = miniSize(); miniArea = (miniArea * d.scaleFactor).coerceIn(0.6f, 1.65f); val (w, h) = miniSize()
          view.translationX -= (w - w0) / 2f; view.translationY -= (h - h0) / 2f; size(w, h)
        }
        return true
      }
      override fun onScaleEnd(d: ScaleGestureDetector) { if (!mini && !locked) { if (pinch > 1.12f && !zoom) crop(true) else if (pinch < 0.9f && zoom) crop(false) } }
    })
    val slop = ViewConfiguration.get(app).scaledTouchSlop; var speedometer: VelocityTracker? = null
    var sx = 0f; var sy = 0f
    view.setOnTouchListener { _, e ->
      // Okienko rusza się pod palcem, więc liczymy współrzędne ekranu.
      val screen = MotionEvent.obtain(e).apply { offsetLocation(e.rawX - e.x, e.rawY - e.y) }
      if (e.actionMasked == MotionEvent.ACTION_DOWN) { scaled = false; dragged = false; dx = view.translationX - e.rawX; dy = view.translationY - e.rawY; sx = e.rawX; sy = e.rawY; speedometer = VelocityTracker.obtain(); if (mini) anim?.cancel() }
      speedometer?.addMovement(screen); zoomer.onTouchEvent(screen); screen.recycle()
      if (mini && !scaled && e.actionMasked == MotionEvent.ACTION_MOVE) {
        if (!dragged && Math.hypot((e.rawX - sx).toDouble(), (e.rawY - sy).toDouble()) > slop) dragged = true
        if (dragged) { view.translationX = e.rawX + dx; view.translationY = e.rawY + dy }
      }
      taps.onTouchEvent(e)
      if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) {
        if (held) { held = false; exo.setPlaybackSpeed(speed); badge.removeCallbacks(hideBadge); fade(badge, false) }
        if (mode == 1) remember(2, app.window.attributes.screenBrightness) else if (mode == 2) remember(3, audio.getStreamVolume(3) / audio.getStreamMaxVolume(3).toFloat())
        if (mode == 1 || mode == 2) mode = 0
        if (mode == 3 && !mini) { mode = 0; if (view.translationY > app.dp(45)) minimize() else view.animate().translationY(0f).setInterpolator(EASE).setDuration(200).start() }
        else if (mini && (dragged || scaled)) drop(speedometer)
        speedometer?.recycle(); speedometer = null
      }
      true
    }
  }
  private fun drop(v: VelocityTracker?) {
    v?.computeCurrentVelocity(160)
    val cx = view.translationX + view.width / 2 + (v?.xVelocity ?: 0f); val i = app.edges
    val outside = view.translationX + view.width * 0.6f < 0 || view.translationX + view.width * 0.4f > root.width || view.translationY + view.height * 0.4f > root.height - i[3]
    if (outside) return close()
    miniLeft = cx < root.width / 2
    val low = i[1] + app.dp(12); val high = (root.height - i[3] - app.dp(92) - miniSize().second).coerceAtLeast(low + 1)
    miniY = ((view.translationY + (v?.yVelocity ?: 0f) - low) / (high - low)).coerceIn(0f, 1f); settle(true)
  }

  // ---- panele ----
  private fun more() {
    val v = current ?: return
    app.sheet(v.title) {
      row(R.drawable.i_text, "Napisy", Subs.NAMES[app.opt("sub")]) { it.close(); subSheet(v) }
      val own = v.size >= 0 && !v.hidden
      if (own) row(R.drawable.i_playlist, "Dodaj do playlisty") { it.close(); app.addToPlaylist(v) }
      if (!v.hidden) row(R.drawable.i_share, if (v.size < 0) "Wyślij link" else "Wyślij film") { it.close(); app.share(v) }
      if (own) row(R.drawable.i_link, "Utwórz link") { it.close(); app.confirmLink(v) }
      if (own && exo.duration > 1000) row(R.drawable.i_cut, "Wytnij fragment lub GIF") { it.close(); cut(v) }
      if (v.size >= 0) row(R.drawable.i_trash, if (v.hidden) "Usuń na stałe" else "Usuń z telefonu", tint = DANGER) { it.close(); app.delete(listOf(v)) }
      film?.let { f -> if (!f.live) row(R.drawable.i_download, "Pobierz film") { it.close(); app.save(f) } }
      val sizes = heights(); val f = film
      if (sizes.size > 1) row(R.drawable.i_tune, "Jakość", if (forced(C.TRACK_TYPE_VIDEO) || exo.videoSize.height == 0) "Zmień" else "Auto (${exo.videoSize.height}p)") { it.close(); quality(sizes) }
      else if (f != null && f.stream == null && f.options.count { it.ext != "m4a" } > 1) row(R.drawable.i_tune, "Jakość", picked?.label) { it.close(); val o = f.options.filter { x -> x.ext != "m4a" }
        app.sheet("Jakość") { chips(o.map { x -> x.label }, o.indexOf(picked)) { i -> open(f, o[i], exo.currentPosition) } } }
      tracks(C.TRACK_TYPE_AUDIO).takeIf { it.size > 1 }?.let { l -> row(R.drawable.i_volume, "Ścieżka dźwiękowa", "Zmień") { it.close(); choose("Ścieżka dźwiękowa", C.TRACK_TYPE_AUDIO, l) } }
      row(R.drawable.i_repeat, "Powtarzanie", toggle = exo.repeatMode == ExoPlayer.REPEAT_MODE_ONE) {
        val on = exo.repeatMode != ExoPlayer.REPEAT_MODE_ONE; exo.repeatMode = if (on) ExoPlayer.REPEAT_MODE_ONE else ExoPlayer.REPEAT_MODE_OFF; on
      }
    }
  }
  private fun cut(v: Video) {
    exo.pause(); val d = exo.duration; val span = Span(app, d) { a, t -> set(a, t) }
    span.from = exo.currentPosition.coerceIn(0, d - 1000); span.to = minOf(d, span.from + 10_000)
    val times = List(2) { app.label("", 15f, TEXT, 1) }
    fun paint() { times[0].text = "Początek ${clock(span.from)}"; times[1].text = "Koniec ${clock(span.to)}"; span.invalidate() }
    change = { a, t -> if (a) span.from = t.coerceIn(0, span.to - 1000) else span.to = t.coerceIn(span.from + 1000, d); exo.setSeekParameters(SeekParameters.CLOSEST_SYNC); exo.seekTo(if (a) span.from else span.to); paint() }
    paint()
    app.sheet("Wytnij fragment") {
      add(span, app.dp(52))
      times.forEachIndexed { i, label -> add(LinearLayout(app).apply {
        gravity = Gravity.CENTER_VERTICAL; addView(label, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = app.dp(8) })
        listOf(-10, -1, 1, 10).forEach { n -> addView(app.label(if (n > 0) "+$n" else "−${-n}", 14f, TEXT, 1).apply { gravity = Gravity.CENTER; background = round(RAISED, app.dpf(12f)); contentDescription = "${if (i == 0) "Początek" else "Koniec"} $n s"; press(this)
          setOnClickListener { set(i == 0, (if (i == 0) span.from else span.to) + n * 1000L) } }, LinearLayout.LayoutParams(app.dp(40), app.dp(38)).apply { marginStart = app.dp(5) }) }
      }, app.dp(48)) }
      note("Fragment wideo zapisuje się bez utraty jakości i może zacząć się chwilę wcześniej. GIF ma do 15 sekund i 10 MB.")
      row(R.drawable.i_cut, "Zapisz jako wideo") { it.close(); make(v, span.from, span.to, false) }
      row(R.drawable.i_film, "Zapisz jako GIF") { if (span.to - span.from > 15_500) app.notice("GIF może mieć do 15 sekund") else { it.close(); make(v, span.from, span.to, true) } }
    }
  }
  private var change: (Boolean, Long) -> Unit = { _, _ -> }
  private fun set(start: Boolean, t: Long) = change(start, t)
  private var making = false
  private fun make(v: Video, from: Long, to: Long, gif: Boolean) {
    if (making) return app.notice("Poprzedni fragment jeszcze się zapisuje")
    making = true; val c = app.applicationContext; val what = if (gif) "Tworzę GIF" else "Zapisuję fragment"; app.notice(what, true); var last = -1
    fun step(p: Int) { if (p != last) { last = p; app.notice("$what $p%", true) } }
    thread {
      runCatching {
        if (gif) Clip.gif(c, v.uri, from, to, ::step).let { f -> try { c.saveMedia(v.title, "gif", "image/gif") { out -> f.inputStream().use { it.copyTo(out) } } } finally { f.delete() } }
        else c.saveMedia("${v.title} fragment", "mp4", "video/mp4") { Clip.cut(c, v.uri, from, to, it, ::step) }
      }.onSuccess { app.notice(if (gif) "GIF zapisany w galerii" else "Fragment zapisany w galerii"); app.reload() }.onFailure { app.notice("Nie zapisano: ${it.message ?: "nieznany błąd"}") }
      making = false
    }
  }
  private fun tracks(type: Int) = exo.currentTracks.groups.filter { it.type == type && it.isSupported }
  private fun forced(type: Int) = exo.trackSelectionParameters.overrides.values.any { it.type == type }
  /** Wysokość obrazu -> numer wersji w transmisji. */
  private fun heights() = tracks(C.TRACK_TYPE_VIDEO).firstOrNull()?.let { g -> (0 until g.length).filter { g.isTrackSupported(it) && g.getTrackFormat(it).height > 0 }.sortedByDescending { g.getTrackFormat(it).bitrate }.distinctBy { g.getTrackFormat(it).height }.sortedByDescending { g.getTrackFormat(it).height }.map { g.getTrackFormat(it).height to it } } ?: emptyList()
  private fun quality(sizes: List<Pair<Int, Int>>) = app.sheet("Jakość") {
    val g = tracks(C.TRACK_TYPE_VIDEO).first(); val on = exo.trackSelectionParameters.overrides[g.mediaTrackGroup]?.trackIndices?.firstOrNull()
    chips(listOf("Auto") + sizes.map { "${it.first}p" }, sizes.indexOfFirst { it.second == on } + 1) { i ->
      exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_VIDEO).apply { if (i > 0) addOverride(TrackSelectionOverride(g.mediaTrackGroup, sizes[i - 1].second)) }.build()
    }
  }
  private fun choose(name: String, type: Int, list: List<Tracks.Group>) = app.sheet(name) {
    fun set(g: Tracks.Group?) { exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon().clearOverridesOfType(type).setTrackTypeDisabled(type, g == null).apply { if (g != null) addOverride(TrackSelectionOverride(g.mediaTrackGroup, 0)) }.build() }
    if (type == C.TRACK_TYPE_TEXT) row(R.drawable.i_close, "Bez napisów") { set(null); it.close() }
    list.forEachIndexed { i, g -> val f = g.getTrackFormat(0); val text = f.label ?: f.language?.let { java.util.Locale.forLanguageTag(it).getDisplayLanguage(java.util.Locale("pl")).replaceFirstChar { c -> c.uppercase() } }?.takeIf { it.isNotBlank() } ?: "Ścieżka ${i + 1}"
      row(if (g.isSelected) R.drawable.i_check else R.drawable.i_volume, text, tint = if (g.isSelected) accent else TEXT) { set(g); it.close() } }
  }
  private fun sleepTimer() = app.sheet("Wyłącznik czasowy") {
    val m = listOf(0, 15, 30, 60)
    if (sleepAt > 0) note("Film zatrzyma się za ${(sleepAt - System.currentTimeMillis()) / 60000 + 1} min")
    chips(listOf("Wyłącz", "15 min", "30 min", "60 min"), if (sleepAt == 0L) 0 else -1) { sleepAt = if (it == 0) 0 else System.currentTimeMillis() + m[it] * 60_000L; refresh() }
  }

  // ---- obraz w obrazie ----
  fun pip() {
    if (current == null) return
    val s = exo.videoSize; val w = s.width.coerceAtLeast(1); val h = s.height.coerceAtLeast(1)
    val ratio = if (s.width == 0) Rational(16, 9) else if (w * 100L > h * 238L) Rational(238, 100) else if (w * 238L < h * 100L) Rational(100, 238) else Rational(w, h)
    runCatching { app.enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(ratio).build()) }
  }
  fun pipChanged(on: Boolean) {
    if (current == null) return
    mini = false; miniBar.visibility = View.GONE; fill()
    if (on) { chrome.animate().cancel(); chrome.visibility = View.GONE } else controls(true)
  }
  fun release() { released = true; peek.open(null); Play.detach(); exo.release() }

  companion object {
    val SKIPS = listOf(5, 10, 15, 30); val HOLDS = listOf(1.5f, 2f, 3f); val SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)
    fun speedName(s: Float) = "${if (s % 1 == 0f) s.toInt().toString() else s.toString().replace('.', ',')}×"
    fun clock(ms: Long): String = android.text.format.DateUtils.formatElapsedTime(ms / 1000).removePrefix("0")
  }
}

/** Dymek z klatką filmu nad paskiem postępu. Czyta tylko najnowsze żądane miejsce. */
class Peek(private val app: Main) {
  private val image = ImageView(app).apply { scaleType = ImageView.ScaleType.CENTER_CROP; background = round(0xCC000000.toInt(), app.dpf(12f)); clipToOutline = true; foreground = GlassView.rim(app.dpf(12f), app.dpf(1f)) }
  private val time = app.label("", 13f, WHITE, 1).apply { gravity = Gravity.CENTER; setShadowLayer(app.dpf(3f), 0f, 0f, Color.BLACK) }
  val view = LinearLayout(app).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE; addView(image, -1, app.dp(95)); addView(time, -1, app.dp(25)) }
  private var uri: Uri? = null; @Volatile private var broken = false; @Volatile private var want = -1L; private var busy = false
  /** Czy w tym filmie da się podejrzeć klatki. */
  val works get() = uri != null && !broken
  fun open(u: Uri?) { uri = u; broken = false; want = -1; hide(); image.setImageDrawable(null) }
  fun hide() { if (view.visibility == View.VISIBLE) fade(view, false) }
  fun show(ms: Long) {
    val u = uri ?: return; if (broken) return hide()
    time.text = Player.clock(ms); if (view.visibility != View.VISIBLE || view.alpha < 1f) fade(view, true); want = ms; if (busy) return
    busy = true
    thread {
      val m = android.media.MediaMetadataRetriever()
      try {
        m.setDataSource(app, u); var done = -1L; var idle = 0
        while (idle < 40 && uri == u) { // czytnik zostaje otwarty jeszcze przez 2 s
          val t = want; if (t < 0 || t == done) { Thread.sleep(50); idle++; continue }
          idle = 0; done = t; val b = m.getScaledFrameAtTime(t * 1000, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 320, 320)
          if (b == null) { broken = true; break }
          app.runOnUiThread { if (uri == u) image.setImageBitmap(b) }
        }
      } catch (e: Exception) { if (uri == u) broken = true } finally { runCatching { m.release() }; app.runOnUiThread { busy = false } }
    }
  }
}
