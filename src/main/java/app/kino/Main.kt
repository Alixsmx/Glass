package app.kino

import android.Manifest
import android.animation.ValueAnimator
import android.graphics.drawable.GradientDrawable
import android.transition.TransitionManager
import android.view.animation.*
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.AudioManager
import android.net.Uri
import android.os.*
import android.provider.MediaStore
import android.util.Size
import android.view.*
import android.widget.*
import androidx.media3.common.*
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread
import kotlin.math.abs

data class Video(val uri: Uri, val name: String, val size: Long, val duration: Long = 0)
private const val FAV = "Ulubione"

class Main : Activity() {
  private val prefs by lazy { getSharedPreferences("kino", 0) }
  private lateinit var player: ExoPlayer
  private lateinit var page: GlassSource
  private lateinit var grid: GridView
  private lateinit var header: TextView
  private lateinit var nav: GlassView
  private lateinit var box: FrameLayout
  private lateinit var top: GlassView
  private lateinit var bottom: GlassView
  private lateinit var mini: TextView
  private lateinit var badge: TextView
  private lateinit var seek: SeekBar
  private lateinit var time: TextView
  private lateinit var play: ImageView
  private lateinit var heart: ImageView
  private lateinit var lens: View
  private var shown = true
  private var glowColor = 0x557C5CFF
  private val glow = GradientDrawable().apply { gradientType = GradientDrawable.RADIAL_GRADIENT; setGradientCenter(0.5f, 0f) }
  private var lastKey = ""
  private var videos = listOf<Video>()
  private var current: Video? = null
  private var tab = 0
  private var album: String? = null
  private var isMini = false
  private var speed = 1f
  private var queue = listOf<Video>()
  private var locked = false
  private var auto = false
  private lateinit var bar: GlassView
  private lateinit var action: ImageView
  private var zoom = false
  private lateinit var video: PlayerView
  private val web by lazy { Web(this) }
  private val sleep = Runnable { player.pause(); toast("Wyłącznik czasowy: pauza") }
  private fun opt(key: String, def: Int = 0) = prefs.getInt(key, def)
  private val skips = listOf(5, 10, 15, 30)
  private val holds = listOf(1.5f, 2f, 3f)
  private val speeds = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)
  private val ui = Handler(Looper.getMainLooper())

  private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
  private fun lp(w: Int, h: Int, g: Int = 0, m: Int = 0) = FrameLayout.LayoutParams(w, h, g).apply { setMargins(m, m, m, m) }
  private fun text(s: String, sp: Float = 15f, click: ((View) -> Unit)? = null) = TextView(this).apply {
    text = s; textSize = sp; setTextColor(Color.WHITE); gravity = Gravity.CENTER
    setPadding(dp(10), dp(10), dp(10), dp(10)); click?.let { f -> setOnClickListener { f(it) } }
  }
  private fun round(color: Int, r: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(r).toFloat() }
  private fun press(v: View) = v.setOnTouchListener { _, e ->
    val down = e.actionMasked == MotionEvent.ACTION_DOWN
    if (down || e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL)
      v.animate().scaleX(if (down) 0.85f else 1f).scaleY(if (down) 0.85f else 1f).setInterpolator(OvershootInterpolator(3f)).setDuration(220).start()
    false
  }
  private fun icon(res: Int, click: () -> Unit) = ImageView(this).apply {
    setImageResource(res); scaleType = ImageView.ScaleType.CENTER_INSIDE; setPadding(dp(8), dp(15), dp(8), dp(15))
    setOnClickListener { click() }; press(this)
  }
  private fun tabButton(label: String, res: Int, i: Int) = text(label, 11f) { show(i) }.apply {
    setCompoundDrawablesWithIntrinsicBounds(0, res, 0, 0); setPadding(0, dp(8), 0, 0); press(this)
  }
  private fun fade(v: View, on: Boolean, dy: Int) {
    v.animate().cancel()
    if (on) {
      v.visibility = View.VISIBLE
      v.animate().alpha(1f).translationY(0f).setInterpolator(DecelerateInterpolator()).setDuration(260).start()
    } else v.animate().alpha(0f).translationY(dp(dy).toFloat()).setDuration(180).withEndAction { v.visibility = View.GONE }.start()
  }
  private fun row(vararg v: View) = LinearLayout(this).apply {
    gravity = Gravity.CENTER
    v.forEach { addView(it, LinearLayout.LayoutParams(0, -2, 1f)) }
  }
  private fun glass(child: View, source: GlassSource) = GlassView(this).apply { addView(child, -1, -2); setSource(source) }
  private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

  override fun onCreate(state: Bundle?) {
    super.onCreate(state)
    player = ExoPlayer.Builder(this).setAudioAttributes(AudioAttributes.DEFAULT, true).setHandleAudioBecomingNoisy(true).build()
    speed = speeds[opt("speed", 2)]
    player.addListener(object : Player.Listener {
      override fun onPlaybackStateChanged(state: Int) {
        if (state == Player.STATE_ENDED && (auto || opt("next") == 1)) step(1)
      }
      override fun onPlayerError(error: PlaybackException) = toast("Nie można odtworzyć tego filmu lub linku")
    })
    val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
    page = GlassSource(this).apply { setBackgroundColor(Color.BLACK) }
    header = text("Filmy", 26f).apply { gravity = Gravity.START }
    grid = GridView(this).apply { numColumns = columns(); horizontalSpacing = dp(8); verticalSpacing = dp(8); clipToPadding = false; setPadding(dp(8), dp(88), dp(8), dp(90)); selector = android.graphics.drawable.ColorDrawable(0) }
    glow.gradientRadius = dp(300).toFloat(); glow.colors = intArrayOf(glowColor, 0)
    page.addView(View(this).apply { background = glow }, lp(-1, dp(300)))
    page.addView(grid)
    lens = View(this).apply { background = round(0x2EFFFFFF, 26) }
    val tabs = FrameLayout(this).apply {
      addView(lens, FrameLayout.LayoutParams(0, -1).apply { setMargins(dp(5), dp(5), dp(5), dp(5)) })
      addView(row(tabButton("Filmy", R.drawable.ic_nav_home_fill, 0), tabButton("Playlisty", R.drawable.ic_menu_folder, 1), tabButton(FAV, R.drawable.ic_meetune_heart, 2), tabButton("Link", R.drawable.ic_transcript_copy, 3)), -1, -1)
      addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
        val w = v.width / 4 - dp(10)
        if (lens.layoutParams.width != w) post { lens.layoutParams.width = w; lens.requestLayout(); lens.translationX = tab * v.width / 4f }
      }
    }
    nav = GlassView(this).apply { addView(tabs, -1, -1); setSource(page) }
    root.addView(nav, lp(-1, dp(64), Gravity.BOTTOM, dp(12)))
    action = icon(R.drawable.ic_meetune_play) { album?.let { playlistMenu(it) } }.apply { visibility = View.GONE }
    bar = GlassView(this).apply {
      addView(LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL; setPadding(dp(10), 0, dp(6), 0)
        background = gradient(dp(24).toFloat(), 0x557C5CFF, 0x2220B8A6, 0x33FF4F7B)
        addView(header, LinearLayout.LayoutParams(0, -2, 1f)); addView(action, dp(52), dp(56))
        addView(icon(R.drawable.ic_settings) { settings() }, dp(52), dp(56))
      }, -1, -1)
      setSource(page)
    }
    root.addView(bar, lp(-1, dp(68), Gravity.TOP, dp(8)))
    root.addView(buildPlayer())
    setContentView(root)
    val perm = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_VIDEO else Manifest.permission.READ_EXTERNAL_STORAGE
    if (checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED) requestPermissions(arrayOf(perm), 1)
    tick()
    if (state == null) incoming(intent)
  }

  override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); incoming(intent) }
  private fun incoming(i: Intent) {
    if (i.action == Intent.ACTION_SEND) i.getStringExtra(Intent.EXTRA_TEXT)?.let { linkDialog(it) }
    if (i.action == Intent.ACTION_VIEW) i.data?.let { open(Video(it, it.lastPathSegment ?: "film", -1)) }
  }
  private fun linkDialog(prefill: String? = null) {
    val clip = getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text?.toString()
    val input = EditText(this).apply { hint = "https://…"; setSingleLine(); setTextColor(Color.WHITE); setText(find(prefill) ?: find(clip) ?: "") }
    sheet("Film z linku", listOf("▶  Odtwórz", "⬇  Pobierz", "🌐  Przeglądarka z blokadą reklam"), header = input) { i ->
      val url = find(input.text.toString())
      if (i == 2) web.browse(url ?: "https://duckduckgo.com") else if (url == null) toast("To nie jest poprawny link") else web.resolve(url, i == 1)
      null
    }
  }
  private fun find(t: String?) = t?.let { Regex("https?://\\S+").find(it)?.value }

  fun playLink(page: String, title: String, url: String, audio: String?, referer: String?) {
    savePosition(); val v = Video(Uri.parse(page), title, -1); current = v; queue = emptyList()
    val http = DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true)
    val headers = mutableMapOf<String, String>()
    referer?.let { headers["Referer"] = it }
    android.webkit.CookieManager.getInstance().getCookie(url)?.let { headers["Cookie"] = it }
    http.setDefaultRequestProperties(headers)
    val factory = DefaultMediaSourceFactory(DefaultDataSource.Factory(this, http))
    val main = factory.createMediaSource(MediaItem.fromUri(url))
    player.setMediaSource(if (audio == null) main else MergingMediaSource(main, factory.createMediaSource(MediaItem.fromUri(audio))))
    start(v)
  }
  fun reload() = load()

  private fun start(v: Video) {
    if (opt("resume", 1) == 1) player.seekTo(prefs.getLong("p:${v.uri}", 0))
    player.repeatMode = if (opt("loop") == 1) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
    player.setPlaybackSpeed(speed); player.prepare(); player.play()
    box.animate().cancel()
    val fresh = box.visibility != View.VISIBLE
    box.visibility = View.VISIBLE; setMini(false)
    box.alpha = if (fresh) 0f else 1f; box.translationY = if (fresh) dp(120).toFloat() else 0f
    box.animate().alpha(1f).translationY(0f).setInterpolator(DecelerateInterpolator(2f)).setDuration(350).start()
  }

  private fun step(n: Int) {
    queue.getOrNull(queue.indexOf(current) + n)?.takeIf { current in queue }?.let { open(it) }
  }

  private fun settings() {
    val keys = listOf("skip" to 1, "hold" to 1, "speed" to 2, "resume" to 1, "pip" to 1, "loop" to 0, "next" to 0, "swipe" to 1, "cols" to 1, "sort" to 0)
    val sizes = listOf(skips.size, holds.size, speeds.size, 2, 2, 2, 2, 2, 3, 3)
    fun value(i: Int): String {
      val x = opt(keys[i].first, keys[i].second)
      return when (i) { 0 -> "${skips[x]} s"; 1 -> "${holds[x]}×"; 2 -> "${speeds[x]}×"; 8 -> "${x + 1}"
        9 -> listOf("najnowsze", "nazwa", "rozmiar")[x]; else -> if (x == 1) "Włączone" else "Wyłączone" }
    }
    sheet("Ustawienia", listOf("⏩  Przewijanie", "👆  Przytrzymanie", "🚀  Domyślna prędkość", "⏯  Wznawianie", "⧉  Automatyczne okienko",
      "🔁  Powtarzanie", "⏭  Następny automatycznie", "🔆  Gesty jasność/głośność", "▦  Kolumny", "↕  Sortowanie"), List(10) { value(it) }) { i ->
      val (k, d) = keys[i]
      prefs.edit().putInt(k, (opt(k, d) + 1) % sizes[i]).apply()
      speed = speeds[opt("speed", 2)]; grid.numColumns = columns(); if (i >= 8) load()
      value(i)
    }
  }

  private fun columns() = (opt("cols", 1) + 1) * if (resources.configuration.orientation == 2) 2 else 1
  override fun onConfigurationChanged(config: android.content.res.Configuration) {
    super.onConfigurationChanged(config); grid.numColumns = columns()
  }

  private fun sleepTimer() {
    val m = listOf(0, 15, 30, 60)
    sheet("Wyłącznik czasowy", listOf("Wyłącz", "15 min", "30 min", "60 min")) { i ->
      ui.removeCallbacks(sleep); if (i > 0) ui.postDelayed(sleep, m[i] * 60_000L); null
    }
  }

  private fun buildPlayer(): View {
    box = FrameLayout(this).apply { setBackgroundColor(Color.BLACK); visibility = View.GONE }
    val source = GlassSource(this)
    video = layoutInflater.inflate(R.layout.video, source, false) as PlayerView
    video.player = player; source.addView(video); box.addView(source)
    val touch = View(this); box.addView(touch); gestures(touch)
    heart = icon(R.drawable.ic_meetune_heart) { current?.let { toggle(FAV, it) } }
    top = glass(row(icon(R.drawable.ic_player_minimize) { setMini(true) }, heart,
      icon(R.drawable.ic_mobile_add) { current?.let { addToAlbum(it) } }, icon(R.drawable.ic_player_pip) { pip() },
      icon(R.drawable.ic_meetune_share) { share() }, icon(R.drawable.ic_transcript_copy) { confirmLink() }), source)
    box.addView(top, lp(-1, dp(56), Gravity.TOP, dp(12)))
    play = icon(R.drawable.ic_meetune_pause) { if (player.isPlaying) player.pause() else player.play() }
    time = text("", 12f)
    seek = SeekBar(this).apply {
      setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(s: SeekBar, p: Int, user: Boolean) { if (user) player.seekTo(p.toLong()) }
        override fun onStartTrackingTouch(s: SeekBar) {}
        override fun onStopTrackingTouch(s: SeekBar) {}
      })
    }
    val controls = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL; addView(seek)
      addView(row(play, time, text("Prędkość") { pickSpeed() }.also { press(it) }, icon(R.drawable.ic_player_fullscreen) {
        requestedOrientation = if (resources.configuration.orientation == 1) 6 else 1
      }))
      addView(row(icon(R.drawable.ic_player_previous) { step(-1) }, icon(R.drawable.ic_player_next) { step(1) },
        text("Kadr", 13f) {
          zoom = !zoom
          video.resizeMode = if (zoom) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
        }, text("🔒", 18f) { locked = true; controls(false); toast("Zablokowano. Przytrzymaj, aby odblokować") }, text("⏾", 20f) { sleepTimer() }))
    }
    bottom = glass(controls, source)
    box.addView(bottom, lp(-1, -2, Gravity.BOTTOM, dp(12)))
    badge = text("2× ▶▶", 16f).apply { background = round(0x99000000.toInt(), 24); visibility = View.GONE; alpha = 0f }
    box.addView(badge, lp(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL, dp(80)))
    mini = text("✕", 18f) { close() }.apply { visibility = View.GONE }
    box.addView(mini, lp(-2, -2, Gravity.TOP or Gravity.END))
    return box
  }

  private fun gestures(v: View) {
    var held = false
    val audio = getSystemService(AudioManager::class.java)
    var startVol = 0; var startLight = 0.5f
    val d = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
      override fun onDown(e: MotionEvent): Boolean {
        startVol = audio.getStreamVolume(3); startLight = window.attributes.screenBrightness.takeIf { it >= 0 } ?: 0.5f
        return true
      }
      override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
        if (isMini) setMini(false) else if (!locked) controls(!shown)
        return true
      }
      override fun onDoubleTap(e: MotionEvent): Boolean {
        val jump = skips[opt("skip", 1)] * 1000
        if (!isMini && !locked) player.seekTo(player.currentPosition + if (e.x < v.width / 2) -jump else jump)
        return true
      }
      override fun onLongPress(e: MotionEvent) {
        if (locked) { locked = false; controls(true); return }
        if (isMini || abs(e.x - v.width / 2) < v.width / 6) return
        held = true; player.setPlaybackSpeed(holds[opt("hold", 1)]); badge.text = "${holds[opt("hold", 1)]}× ▶▶"; fade(badge, true, 0)
      }
      override fun onScroll(a: MotionEvent?, b: MotionEvent, x: Float, y: Float): Boolean {
        if (a == null || isMini || locked || opt("swipe", 1) == 0 || abs(b.y - a.y) < abs(b.x - a.x)) return false
        val delta = (a.y - b.y) / v.height
        if (a.x < v.width / 2) window.attributes = window.attributes.apply { screenBrightness = (startLight + delta).coerceIn(0.01f, 1f) }
        else audio.setStreamVolume(3, (startVol + delta * audio.getStreamMaxVolume(3)).toInt().coerceIn(0, audio.getStreamMaxVolume(3)), 1)
        return true
      }
    })
    v.setOnTouchListener { _, e ->
      d.onTouchEvent(e)
      if (held && (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL)) {
        held = false; player.setPlaybackSpeed(speed); fade(badge, false, -20)
      }
      true
    }
  }

  private fun tick() {
    val d = player.duration.coerceAtLeast(0)
    seek.max = d.toInt(); seek.progress = player.currentPosition.toInt()
    time.text = "${clock(player.currentPosition)} / ${clock(d)}"
    play.setImageResource(if (player.isPlaying) R.drawable.ic_meetune_pause else R.drawable.ic_meetune_play)
    heart.setImageResource(if (current?.uri.toString() in items(FAV)) R.drawable.ic_meetune_heart_filled else R.drawable.ic_meetune_heart)
    box.keepScreenOn = player.isPlaying
    ui.postDelayed(::tick, 500)
  }
  private fun clock(ms: Long) = android.text.format.DateUtils.formatElapsedTime(ms / 1000)

  private fun load() {
    val list = mutableListOf<Video>()
    contentResolver.query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, arrayOf("_id", "_display_name", "_size", "duration"), null, null, "date_added DESC")?.use {
      while (it.moveToNext()) list += Video(ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, it.getLong(0)), it.getString(1) ?: "film", it.getLong(2), it.getLong(3))
    }
    videos = when (opt("sort")) { 1 -> list.sortedBy { it.name.lowercase() }; 2 -> list.sortedByDescending { it.size }; else -> list }
    show(tab, album)
  }

  private fun names() = listOf(FAV) + prefs.getStringSet("albums", emptySet())!!.sorted()
  private fun items(name: String) = prefs.getStringSet("a:$name", emptySet())!!

  private fun show(t: Int, open: String? = null) {
    if (t == 3) return linkDialog()
    tab = t; album = open
    header.text = open ?: listOf("Filmy", "Playlisty", FAV)[t]
    lens.animate().translationX(t * (nav.width / 4f)).setInterpolator(OvershootInterpolator(1.2f)).setDuration(420).start()
    ValueAnimator.ofArgb(glowColor, intArrayOf(0x557C5CFF, 0x5520B8A6, 0x55FF4F7B)[t]).apply {
      duration = 450; addUpdateListener { glowColor = it.animatedValue as Int; glow.colors = intArrayOf(glowColor, 0) }; start()
    }
    if (lastKey != "$t/$open") {
      lastKey = "$t/$open"
      grid.layoutAnimation = LayoutAnimationController(AnimationSet(true).apply {
        addAnimation(AlphaAnimation(0f, 1f)); addAnimation(TranslateAnimation(0f, 0f, dp(40).toFloat(), 0f))
        duration = 320; interpolator = DecelerateInterpolator()
      }, 0.08f)
      grid.scheduleLayoutAnimation()
    }
    action.visibility = if (t == 1 && open != null) View.VISIBLE else View.GONE
    if (t == 1 && open == null) { showPlaylists(); return }
    val filter = if (t == 2) FAV else open
    val list = if (filter == null) videos else videos.filter { it.uri.toString() in items(filter) }
    grid.adapter = object : BaseAdapter() {
      override fun getCount() = list.size
      override fun getItem(i: Int) = list[i]
      override fun getItemId(i: Int) = i.toLong()
      override fun getView(i: Int, old: View?, parent: ViewGroup): View {
        val cell = old as? LinearLayout ?: LinearLayout(this@Main).apply {
          orientation = LinearLayout.VERTICAL
          addView(FrameLayout(context).apply {
            background = round(0xFF111111.toInt(), 20); clipToOutline = true
            addView(ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }, -1, -1)
            addView(text("", 11f).apply { background = round(0xB0000000.toInt(), 10); setPadding(dp(7), dp(2), dp(7), dp(2)) },
              lp(-2, -2, Gravity.BOTTOM or Gravity.END, dp(7)))
          }, -1, dp(112))
          addView(text("", 13f).apply { setSingleLine(); ellipsize = android.text.TextUtils.TruncateAt.END })
        }
        val frame = cell.getChildAt(0) as FrameLayout
        val image = frame.getChildAt(0) as ImageView
        (frame.getChildAt(1) as TextView).text = clock(list[i].duration)
        val uri = list[i].uri
        (cell.getChildAt(1) as TextView).text = list[i].name.substringBeforeLast('.')
        image.tag = uri; image.setImageDrawable(null)
        thumbs.execute {
          val bitmap = runCatching { contentResolver.loadThumbnail(uri, Size(400, 240), null) }.getOrNull()
          ui.post { if (image.tag == uri) { image.setImageBitmap(bitmap); image.alpha = 0f; image.animate().alpha(1f).setDuration(250).start() } }
        }
        return cell
      }
    }
    grid.setOnItemClickListener { _, _, i, _ -> auto = false; queue = list; open(list[i]) }
    grid.setOnItemLongClickListener { _, _, i, _ ->
      if (filter != null) toggle(filter, list[i]) else addToAlbum(list[i])
      true
    }
  }
  private val thumbs = java.util.concurrent.Executors.newFixedThreadPool(2)

  private fun showPlaylists() {
    val n = names()
    grid.adapter = object : BaseAdapter() {
      override fun getCount() = n.size + 1
      override fun getItem(i: Int) = i
      override fun getItemId(i: Int) = i.toLong()
      override fun getView(i: Int, old: View?, parent: ViewGroup): View = text(
        if (i == n.size) "＋\nNowa playlista" else "${if (n[i] == FAV) "♥" else "♫"}\n${n[i]}\n${items(n[i]).size} filmów", 16f).apply {
        val color = listOf(0xFF7C5CFF, 0xFF20B8A6, 0xFFFF4F7B, 0xFFFFA23A)[i % 4].toInt()
        background = gradient(dp(26).toFloat(), color and 0x99FFFFFF.toInt(), 0x22FFFFFF, 0x11000000).apply { setStroke(dp(1), 0x40FFFFFF) }
        layoutParams = AbsListView.LayoutParams(-1, dp(140))
      }
    }
    grid.setOnItemClickListener { _, _, i, _ -> if (i == n.size) newPlaylist(null) else show(1, n[i]) }
    grid.setOnItemLongClickListener { _, _, i, _ -> if (i < n.size) playlistMenu(n[i]); true }
  }

  private fun askName(title: String, done: (String) -> Unit) {
    val input = EditText(this).apply { hint = "Nazwa"; setSingleLine(); setTextColor(Color.WHITE) }
    sheet(title, listOf("Zapisz"), header = input) {
      val name = input.text.toString().trim()
      if (name.isNotEmpty() && name !in names()) done(name) else toast("Wpisz nową nazwę")
      null
    }
  }

  private fun saveNames(set: Set<String>) = prefs.edit().putStringSet("albums", set).apply()

  private fun newPlaylist(v: Video?) = askName("Nowa playlista") {
    saveNames(prefs.getStringSet("albums", emptySet())!! + it)
    if (v != null) toggle(it, v) else show(tab, album)
  }

  private fun playlistMenu(name: String) {
    val options = mutableListOf("▶  Odtwórz wszystko", "🔀  Odtwórz losowo")
    if (name != FAV) options += listOf("✏  Zmień nazwę", "🗑  Usuń playlistę")
    sheet(name, options) { i ->
      val list = videos.filter { it.uri.toString() in items(name) }
      val others = prefs.getStringSet("albums", emptySet())!! - name
      when (i) {
        0, 1 -> if (list.isEmpty()) toast("Playlista jest pusta") else { queue = if (i == 1) list.shuffled() else list; auto = true; open(queue[0]) }
        2 -> askName("Zmień nazwę") { new ->
          prefs.edit().putStringSet("a:$new", items(name).toSet()).remove("a:$name").apply()
          saveNames(others + new); show(1)
        }
        else -> sheet("Usunąć „$name”?", listOf("Usuń (filmy zostają)")) { saveNames(others); prefs.edit().remove("a:$name").apply(); show(1); null }
      }
      null
    }
  }

  private fun toggle(name: String, v: Video) {
    if (v.size < 0) return toast("Albumy działają dla plików z telefonu")
    val set = items(name).toMutableSet()
    val added = set.add(v.uri.toString()); if (!added) set.remove(v.uri.toString())
    prefs.edit().putStringSet("a:$name", set).apply()
    toast(if (added) "Dodano: $name" else "Usunięto: $name")
    if (name == FAV) heart.animate().scaleX(1.5f).scaleY(1.5f).setDuration(140).withEndAction { heart.animate().scaleX(1f).scaleY(1f).setInterpolator(OvershootInterpolator(4f)).start() }.start()
    show(tab, album)
  }

  private fun addToAlbum(v: Video) {
    if (v.size < 0) return toast("Playlisty działają dla plików z telefonu")
    val n = names()
    sheet("Dodaj do playlisty", n + "➕  Nowa playlista", n.map { if (v.uri.toString() in items(it)) "✓" else "＋" }) { i ->
      if (i < n.size) toggle(n[i], v) else newPlaylist(v)
      null
    }
  }

  private fun savePosition() {
    val v = current ?: return
    val p = player.currentPosition
    prefs.edit().putLong("p:${v.uri}", if (player.duration - p < 5000) 0 else p).apply()
  }

  private fun open(v: Video) {
    savePosition(); current = v
    player.setMediaItem(MediaItem.fromUri(v.uri)); start(v)
  }

  private fun controls(on: Boolean) {
    shown = on; fade(top, on, -40); fade(bottom, on, 60)
  }

  private fun setMini(on: Boolean) {
    isMini = on
    if (!isInPictureInPictureMode) TransitionManager.beginDelayedTransition(box.parent as ViewGroup)
    box.background = round(Color.BLACK, if (on) 20 else 0); box.clipToOutline = on; box.elevation = if (on) dp(12).toFloat() else 0f
    box.layoutParams = if (on) FrameLayout.LayoutParams(dp(220), dp(124), Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dp(12), dp(88)) } else lp(-1, -1)
    controls(!on); mini.visibility = if (on) View.VISIBLE else View.GONE
    if (on) requestedOrientation = -1
  }

  private fun close() {
    savePosition(); current = null; isMini = false; locked = false
    box.animate().alpha(0f).translationY(dp(80).toFloat()).setDuration(220).withEndAction { player.stop(); box.visibility = View.GONE }.start()
  }

  private fun pickSpeed() {
    sheet("Prędkość", speeds.map { "$it×" }) { i -> speed = speeds[i]; player.setPlaybackSpeed(speed); null }
  }

  private fun pip() {
    if (current != null) runCatching { enterPictureInPictureMode(PictureInPictureParams.Builder().build()) }
  }
  override fun onUserLeaveHint() { if (opt("pip", 1) == 1 && player.isPlaying && !isMini) pip() }
  override fun onPictureInPictureModeChanged(pip: Boolean, config: android.content.res.Configuration) {
    super.onPictureInPictureModeChanged(pip, config)
    nav.visibility = if (pip) View.GONE else View.VISIBLE
    bar.visibility = nav.visibility
    if (current != null) { setMini(false); controls(!pip) }
  }

  private fun share() {
    val v = current ?: return
    if (v.size < 0) return startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, v.uri.toString()), "Wyślij link"))
    val send = Intent(Intent.ACTION_SEND).setType("video/*").putExtra(Intent.EXTRA_STREAM, v.uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    send.clipData = ClipData.newRawUri("", v.uri)
    startActivity(Intent.createChooser(send, "Wyślij film"))
  }

  private fun confirmLink() {
    val v = current ?: return
    if (v.size < 0) return share()
    if (v.size > 1_000_000_000) return toast("Limit linku to 1 GB")
    AlertDialog.Builder(this).setTitle("Utworzyć link?")
      .setMessage("Film trafi na publiczny hosting Litterbox. Każdy, kto ma link, może go obejrzeć i pobrać. Plik znika po 72 godzinach.")
      .setPositiveButton("Wyślij") { _, _ -> upload(v) }.setNegativeButton("Anuluj", null).show()
  }

  private fun upload(v: Video) {
    toast("Wysyłam… nie zamykaj aplikacji")
    thread {
      val result = runCatching {
        val b = "kino${System.currentTimeMillis()}"
        val c = URL("https://litterbox.catbox.moe/resources/internals/api.php").openConnection() as HttpURLConnection
        c.doOutput = true; c.requestMethod = "POST"; c.setChunkedStreamingMode(65536)
        c.setRequestProperty("Content-Type", "multipart/form-data; boundary=$b")
        c.setRequestProperty("User-Agent", "KinoGlass/1.0")
        c.outputStream.use { out ->
          fun field(n: String, value: String) = out.write("--$b\r\nContent-Disposition: form-data; name=\"$n\"\r\n\r\n$value\r\n".toByteArray())
          field("reqtype", "fileupload"); field("time", "72h")
          val ext = v.name.substringAfterLast('.', "mp4").filter { it.isLetterOrDigit() }
          out.write("--$b\r\nContent-Disposition: form-data; name=\"fileToUpload\"; filename=\"film.$ext\"\r\nContent-Type: video/mp4\r\n\r\n".toByteArray())
          contentResolver.openInputStream(v.uri)!!.use { it.copyTo(out) }
          out.write("\r\n--$b--\r\n".toByteArray())
        }
        c.inputStream.bufferedReader().readText().trim().also { check(it.startsWith("https://")) }
      }
      runOnUiThread {
        result.onSuccess {
          val link = BuildConfig.PAGE + "#" + it
          startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link), "Wyślij link"))
        }.onFailure { toast("Nie udało się wysłać: ${it.message}") }
      }
    }
  }

  override fun onResume() {
    super.onResume()
    val perm = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_VIDEO else Manifest.permission.READ_EXTERNAL_STORAGE
    if (checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED || Build.VERSION.SDK_INT >= 34) load()
  }
  override fun onRequestPermissionsResult(code: Int, p: Array<out String>, r: IntArray) = load()
  override fun onStop() { super.onStop(); savePosition(); player.pause() }
  override fun onDestroy() { super.onDestroy(); ui.removeCallbacksAndMessages(null); thumbs.shutdown(); player.release() }
  @Deprecated("Deprecated in Java")
  override fun onBackPressed() {
    when {
      current != null && !isMini -> setMini(true)
      tab == 1 && album != null -> show(1)
      else -> super.onBackPressed()
    }
  }
}
