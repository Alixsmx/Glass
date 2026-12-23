package app.kino

import android.Manifest
import android.app.Activity
import android.content.*
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.*
import android.provider.MediaStore
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.*
import android.view.inputmethod.InputMethodManager
import android.widget.*
import androidx.media3.common.util.UnstableApi
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

const val FAV = "Ulubione"
const val DANGER = 0xFFFF8A7A.toInt()
private val KINDS = listOf("Wszystko", "MP4", "GIF", "Inne", "Pobrane")
private val LOOKS = listOf("Szkło", "AMOLED", "Kolor")

@UnstableApi
class Main : Activity() {
  val prefs: SharedPreferences by lazy { getSharedPreferences("kino", 0) }
  fun opt(key: String, def: Int = 0) = prefs.getInt(key, def)
  val edges = IntArray(4)
  private val ui = Handler(Looper.getMainLooper())
  private lateinit var player: Player
  private lateinit var web: Web
  private lateinit var gif: Gif
  private lateinit var kinds: GlassView
  private lateinit var tools: GlassView
  private lateinit var eraser: TextView
  private lateinit var root: FrameLayout
  private lateinit var grid: RecyclerView
  private lateinit var library: Library
  private lateinit var nav: GlassView
  private lateinit var tabs: NavBar
  private lateinit var head: FrameLayout
  private lateinit var title: TextView
  private lateinit var search: EditText
  private lateinit var buttons: LinearLayout
  private lateinit var action: ImageView
  private lateinit var back: ImageView
  private lateinit var fade: FadeFrame
  private lateinit var glow: Glow
  private lateinit var ring: Ring
  private lateinit var load: View
  private lateinit var pill: TextView
  private var videos = listOf<Video>(); private var loaded = false
  private var kind = 0; private val picks = LinkedHashSet<String>(); private var picking = false; private var doomed = listOf<Video>()
  private var update: Update? = null; private var percent: Int? = null; private var apk: File? = null
  private var tab = 0; private var album: String? = null; private var searching = false; private var scrolled = 0
  private val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_VIDEO else Manifest.permission.READ_EXTERNAL_STORAGE
  private val images = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else permission
  private val allowed get() = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

  override fun onCreate(state: Bundle?) {
    super.onCreate(state)
    setLook(opt("look"), opt("accent"))
    window.statusBarColor = 0; window.navigationBarColor = 0; window.isNavigationBarContrastEnforced = false
    window.attributes = window.attributes.apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES }
    root = FrameLayout(this).apply { setBackgroundColor(BG) }
    player = Player(this); web = Web(this); gif = Gif(this)

    library = Library(this, ::tap, ::hold); library.loaded = ::tint
    grid = RecyclerView(this).apply {
      layoutManager = GridLayoutManager(context, columns()).apply { spanSizeLookup = library.spans }
      adapter = library; clipToPadding = false; overScrollMode = View.OVER_SCROLL_NEVER; setHasFixedSize(true); setItemViewCacheSize(8)
      addOnScrollListener(object : RecyclerView.OnScrollListener() { override fun onScrolled(r: RecyclerView, x: Int, y: Int) = shrink() })
    }
    glow = Glow(this); fade = FadeFrame(this).apply { addView(grid, -1, -1) }
    val page = GlassSource(this).apply { setBackgroundColor(BG); addView(glow, box(-1, dp(560), Gravity.TOP)); addView(fade, -1, -1) }
    root.addView(page, -1, -1)

    title = label("Filmy", 32f, TEXT, 2).apply { pivotX = 0f }
    search = EditText(this).apply {
      style(17f); hint = "Szukaj filmu"; setHintTextColor(MUTED); background = null; setSingleLine(); visibility = View.GONE; setPadding(0, 0, 0, 0); imeOptions = 3
      addTextChangedListener(object : TextWatcher {
        override fun afterTextChanged(s: Editable) { if (searching) { show(); grid.scrollToPosition(0) } }
        override fun beforeTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {}
        override fun onTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {}
      })
    }
    back = icon(R.drawable.i_back, "Wstecz") { onBackPressed() }.apply { visibility = View.GONE }
    action = icon(R.drawable.i_select, "Zaznacz") { album?.let { playlistMenu(it) } ?: pick(true) }
    ring = Ring(this).apply { visibility = View.GONE; setOnClickListener { loads() } }
    buttons = LinearLayout(this).apply {
      addView(glass(page, 23f, ring).also { it.visibility = View.GONE; load = it }, LinearLayout.LayoutParams(dp(46), dp(46)).apply { marginEnd = dp(8) })
      addView(glass(page, 23f, LinearLayout(context).apply {
        addView(action, dp(46), dp(46)); addView(icon(R.drawable.i_search, "Szukaj") { find(true) }, dp(46), dp(46)); addView(icon(R.drawable.i_tune, "Ustawienia") { settings() }, dp(46), dp(46)) }), -2, dp(46))
    }
    head = FrameLayout(this).apply {
      addView(LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL; addView(back, LinearLayout.LayoutParams(dp(46), dp(46)).apply { marginStart = -dp(10) })
        addView(title, LinearLayout.LayoutParams(0, -2, 1f)); addView(search, LinearLayout.LayoutParams(0, dp(46), 1f)); addView(buttons)
      }, -1, -1)
    }
    root.addView(head, box(-1, dp(56), Gravity.TOP))
    kinds = glass(page, 22f, Kinds(this, KINDS) { kind = it; show { grid.scrollToPosition(0) } }); root.addView(kinds, box(-2, dp(44), Gravity.TOP))

    tabs = NavBar(this, listOf("Filmy" to R.drawable.i_film, "Playlisty" to R.drawable.i_playlist, FAV to R.drawable.i_heart, "Link" to R.drawable.i_link)) { if (it == 3) linkSheet() else go(it) }
    nav = glass(page, 32f, tabs.apply { layoutParams = FrameLayout.LayoutParams(-1, -1) }); root.addView(nav, box(-1, dp(64), Gravity.BOTTOM))
    tabs.lens = Lens(this, nav, tabs).also { root.addView(it, box(0, 0)) }
    fun tool(icon: Int, name: String, tint: Int = TEXT, click: () -> Unit) = label(name, 11f, tint, 1).apply {
      gravity = Gravity.CENTER; setCompoundDrawables(null, getDrawable(icon)!!.mutate().apply { setTint(tint); setBounds(0, 0, dp(22), dp(22)) }, null, null); compoundDrawablePadding = dp(4); setPadding(0, dp(11), 0, dp(9)); press(this); contentDescription = name; setOnClickListener { click() } }
    eraser = tool(R.drawable.i_trash, "Usuń", DANGER) { chosen()?.let { delete(it) } }.apply { contentDescription = "Usuń zaznaczone" }
    tools = glass(page, 32f, LinearLayout(this).apply {
      setPadding(dp(6), 0, dp(6), 0); layoutParams = FrameLayout.LayoutParams(-1, -1)
      listOf(tool(R.drawable.i_select, "Wszystkie") { val all = visible().map { it.uri.toString() }; if (picks.containsAll(all)) picks.clear() else picks += all; marked() },
        tool(R.drawable.i_playlist, "Do playlisty") { chosen()?.let { addAll(it) } }, tool(R.drawable.i_share, "Wyślij") { chosen()?.let { share(it) } }, eraser).forEach { addView(it, LinearLayout.LayoutParams(0, -1, 1f)) }
    }).apply { visibility = View.GONE; isClickable = true }; root.addView(tools, box(-1, dp(64), Gravity.BOTTOM))
    root.addView(gif.view, -1, -1); root.addView(web.view, -1, -1); root.addView(player.view, FrameLayout.LayoutParams(-1, -1))
    pill = label("", 14f, TEXT, 1).apply { isSingleLine = false; maxLines = 2; gravity = Gravity.CENTER; background = round(0xF0222228.toInt(), dpf(22f)).apply { setStroke(dp(1), 0x26FFFFFF) }; setPadding(dp(18), dp(11), dp(18), dp(11)); elevation = dpf(20f); visibility = View.GONE }
    root.addView(pill, box(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL, dp(24), 0, dp(24)))
    setContentView(root); bars()

    Loader.listener = ::progress; progress(null, false)
    root.setOnApplyWindowInsetsListener { _, i -> layout(i); i }
    root.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob -> if ((r - l != or - ol || b - t != ob - ot) && !isInPictureInPictureMode) root.post { root.requestApplyInsets(); player.insets(edges[0], edges[1], edges[2], edges[3]) } }
    if (!allowed) requestPermissions(arrayOf(permission), 1)
    heads(); show(); if (state == null) incoming(intent)
  }

  @Suppress("DEPRECATION")
  private fun layout(i: WindowInsets) {
    if (isInPictureInPictureMode) return
    val c = i.displayCutout
    edges[0] = maxOf(i.stableInsetLeft, c?.safeInsetLeft ?: 0); edges[1] = maxOf(i.stableInsetTop, c?.safeInsetTop ?: 0)
    edges[2] = maxOf(i.stableInsetRight, c?.safeInsetRight ?: 0); edges[3] = maxOf(i.stableInsetBottom, c?.safeInsetBottom ?: 0)
    place(); web.insets(edges[0], edges[1], edges[2], maxOf(edges[3], i.systemWindowInsetBottom))
  }
  private fun place() {
    val (l, t, r, b) = edges.toList(); val low = t + dp(if (kinds.visibility == View.VISIBLE) 122 else 76)
    grid.setPadding(l + dp(10), low, r + dp(10), b + dp(104))
    kinds.layoutParams = box(-2, dp(44), Gravity.TOP, l + dp(14), t + dp(66), r + dp(14))
    head.layoutParams = box(-1, dp(56), Gravity.TOP, l + dp(20), t + dp(6), r + dp(14))
    nav.layoutParams = box(minOf(dp(480), (root.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels) - dp(28)), dp(64), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, 0, 0, 0, b + dp(12))
    tools.layoutParams = nav.layoutParams.let { FrameLayout.LayoutParams(it as FrameLayout.LayoutParams) }
    fade.edges(low + dp(4), b + dp(84))
    pill.layoutParams = box(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL, dp(24), low - dp(8), dp(24))
    player.insets(l, t, r, b); gif.insets(l, t, r)
  }
  @Suppress("DEPRECATION")
  fun bars() {
    val hide = player.immersive || web.fullscreen
    window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
      if (hide) View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY else 0
  }
  /** Tytuł maleje razem z przewijaniem. */
  private fun shrink() {
    val first = grid.layoutManager?.findViewByPosition(0)
    scrolled = if (first == null) (if (library.itemCount > 0) 999 else 0) else grid.paddingTop + dp(6) - first.top
    val t = (scrolled / dpf(90f)).coerceIn(0f, 1f); title.pivotY = title.height / 2f; title.scaleX = mix(1f, 0.72f, t); title.scaleY = title.scaleX; glow.shift = minOf(scrolled, dp(700)).toFloat(); tint()
  }
  /** Poświata bierze kolory z dwóch pierwszych widocznych filmów. */
  private fun tint() {
    val m = grid.layoutManager as GridLayoutManager; val i = m.findFirstVisibleItemPosition().coerceAtLeast(0)
    val found = (i until minOf(i + 6, library.itemCount)).mapNotNull { library.uri(it)?.let(library.thumbs::tone) }.take(2)
    if (found.isNotEmpty()) glow.paint(found[0], found.last())
  }
  fun columns() = (opt("cols", 1) + 1) * if (resources.configuration.orientation == 2) 2 else 1
  // ---- pobieranie ----
  fun load(job: Job) {
    if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
    runCatching { Loader.start(this, job) }.onSuccess { notice("Pobieram w tle: ${job.name}") }.onFailure { notice("Nie można rozpocząć pobierania") }
  }
  fun save(f: Film) = web.save(f)
  private fun progress(text: String?, fresh: Boolean) {
    text?.let { notice(it) }; if (fresh) reload()
    val j = Loader.current; ring.percent = j?.percent ?: 0; ring.visibility = if (j == null && Loader.waiting.isEmpty()) View.GONE else View.VISIBLE; load.visibility = ring.visibility
  }
  private fun loads() = sheet("Pobieranie") {
    (listOfNotNull(Loader.current) + Loader.waiting).forEach { j -> row(R.drawable.i_close, j.name, if (j === Loader.current) j.text else "Czeka") { it.close(); Loader.stop(j) } }
    note("Dotknij filmu, aby anulować. Pobieranie działa też po wyjściu z aplikacji.")
  }

  override fun onConfigurationChanged(c: Configuration) {
    super.onConfigurationChanged(c); if (isInPictureInPictureMode) return
    (grid.layoutManager as GridLayoutManager).spanCount = columns(); library.notifyDataSetChanged(); player.controls(player.full)
  }

  // ---- komunikaty ----
  private val hidePill = Runnable { fade(pill, false, -16) }
  /** Krótki komunikat, a z stay = true pasek postępu, który sam nie znika. */
  fun quiet() = hidePill.run()
  fun notice(s: String, stay: Boolean = false, click: (() -> Unit)? = null) = runOnUiThread {
    if (isDestroyed) return@runOnUiThread
    pill.text = s; pill.setOnClickListener { if (click != null) click() else hidePill.run() }
    ui.removeCallbacks(hidePill); if (pill.visibility != View.VISIBLE || pill.alpha < 1f) fade(pill, true, -16)
    if (!stay) ui.postDelayed(hidePill, 3000)
  }

  // ---- lista ----
  fun reload() { if (allowed || Build.VERSION.SDK_INT >= 34) thread {
    val list = ArrayList<Pair<Long, Video>>()
    fun read(base: Uri, gifs: Boolean) = runCatching { contentResolver.query(base, arrayOf("_id", "_display_name", "_size", "date_added", "mime_type", "relative_path") + if (gifs) emptyArray() else arrayOf("duration"), if (gifs) "mime_type='image/gif'" else null, null, "date_added DESC")?.use {
      while (it.moveToNext()) { val name = it.getString(1) ?: "film"; val path = it.getString(5) ?: ""
        list += it.getLong(3) to Video(ContentUris.withAppendedId(base, it.getLong(0)), name, it.getLong(2), if (gifs) 0 else it.getLong(6), if (gifs) GIF else if (it.getString(4) == "video/mp4") MP4 else OTHER, "KinoGlass" in path || "FH odtwarzacz" in path) }
    } }.isSuccess
    val ok = read(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, false); if (Build.VERSION.SDK_INT >= 34 || checkSelfPermission(images) == PackageManager.PERMISSION_GRANTED) read(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true)
    runOnUiThread { if (ok && !isDestroyed) { videos = list.sortedByDescending { it.first }.map { it.second }; loaded = true; if (picking) { picks.retainAll(videos.mapTo(HashSet()) { it.uri.toString() }); marked() } else show() } }
  } }
  fun refresh() { if (::library.isInitialized && !isDestroyed) { player.refresh(); show() } }
  private fun names() = listOf(FAV) + prefs.getStringSet("albums", emptySet())!!.sorted()
  fun items(name: String): Set<String> = prefs.getStringSet("a:$name", emptySet())!!
  private fun position(v: Video) = prefs.getLong("p:${v.uri}", 0)
  private fun clip(v: Video) = Item.Clip(v, if (v.duration > 0) (position(v) / v.duration.toFloat()).coerceIn(0f, 1f) else 0f, if (picking) v.uri.toString() in picks else null)
  private fun visible(): List<Video> {
    val filter = if (tab == 2) FAV else album; val own = filter?.let { items(it) }; val q = search.text.toString().trim().lowercase()
    val list = videos.filter { (own == null || it.uri.toString() in own) && (tab != 0 || kind == 0 || (if (kind == 4) it.mine else it.kind == kind)) && (!searching || q.isEmpty() || q in it.title.lowercase()) }
    return when (opt("sort")) { 1 -> list.sortedBy { it.title.lowercase() }; 2 -> list.sortedByDescending { it.size }; else -> list }
  }

  private fun go(t: Int, open: String? = null) {
    if (picking) pick(false); if (searching) find(false)
    if (t == tab && open == album) { grid.smoothScrollToPosition(0); return }
    tab = t; album = open; tabs.select(t); heads()
    grid.animate().cancel(); grid.alpha = 0f; grid.translationY = dpf(14f)
    show { grid.scrollToPosition(0); grid.animate().alpha(1f).translationY(0f).setInterpolator(EASE).setDuration(260).start() }
  }
  /** Nagłówek zależny od miejsca, wyszukiwania i zaznaczania. */
  private fun heads() {
    fun show(v: View, on: Boolean) { v.visibility = if (on) View.VISIBLE else View.GONE }
    title.text = if (picking) "Zaznaczono ${picks.size}" else album ?: listOf("Filmy", "Playlisty", FAV)[tab]
    show(title, picking || !searching); show(search, searching && !picking); show(buttons, !picking && !searching); show(back, picking || searching || album != null); show(kinds, tab == 0)
    show(action, tab != 1 || album != null); action.setImageResource(if (album == null) R.drawable.i_select else R.drawable.i_more); action.contentDescription = if (album == null) "Zaznacz" else "Opcje playlisty"
    place()
  }
  // ---- zaznaczanie i usuwanie ----
  private fun pick(on: Boolean, first: Video? = null) {
    picking = on; picks.clear(); first?.let { picks += it.uri.toString() }; fade(nav, !on, 24); fade(tools, on, 24); marked()
  }
  private fun marked() { heads(); val n = videos.filter { it.uri.toString() in picks }.sumOf { it.size }; eraser.text = if (picks.isEmpty()) "Usuń" else "Usuń ${Library.size(n)}"; show() }
  private fun mark(v: Video) { val k = v.uri.toString(); if (!picks.add(k)) picks.remove(k); marked() }
  private fun chosen() = videos.filter { it.uri.toString() in picks }.ifEmpty { notice("Najpierw zaznacz filmy"); null }
  /** Usuwa pliki z telefonu na stałe. O potwierdzenie prosi system, a na Androidzie 10 aplikacja. */
  fun delete(list: List<Video>) {
    doomed = list.filter { it.size >= 0 }.take(2000); if (doomed.isEmpty()) return
    if (Build.VERSION.SDK_INT >= 30) runCatching { startIntentSenderForResult(MediaStore.createDeleteRequest(contentResolver, doomed.map { it.uri }).intentSender, 5, null, 0, 0, 0) }.onFailure { notice("Nie można usunąć tych plików") }
    else sheet("Usunąć z telefonu?") { note("Tych plików nie da się przywrócić: ${doomed.size}."); button("Usuń na stałe") { erase() } }
  }
  private fun erase() { val list = doomed; thread {
    for (v in list) try { contentResolver.delete(v.uri, null, null) } catch (e: Exception) {
      val ask = (e as? android.app.RecoverableSecurityException)?.userAction?.actionIntent?.intentSender
      return@thread runOnUiThread { if (ask == null || runCatching { startIntentSenderForResult(ask, 5, null, 0, 0, 0) }.isFailure) notice("Nie można usunąć tych plików") }
    }
    runOnUiThread { if (!isDestroyed) gone(list) }
  } }
  private fun gone(list: List<Video>) {
    val keys = list.mapTo(HashSet()) { it.uri.toString() }; if (player.current?.uri.toString() in keys) player.close(); if (gif.shown) gif.close()
    prefs.edit().apply { keys.forEach { remove("p:$it") }; names().forEach { putStringSet("a:$it", items(it) - keys) } }.apply()
    videos = videos.filter { it.uri.toString() !in keys }; if (picking) pick(false) else show()
    notice("Usunięto ${list.size} · zwolniono ${Library.size(list.sumOf { it.size })}")
  }
  @Deprecated("Deprecated in Java")
  public override fun onActivityResult(code: Int, result: Int, data: Intent?) { if (code == 5 && result == RESULT_OK) { if (Build.VERSION.SDK_INT >= 30) gone(doomed) else erase() } }

  // ---- aktualizacje ----
  private fun checkUpdate(tell: Boolean = false) {
    if (!tell && System.currentTimeMillis() - checked < 3_600_000) return
    checked = System.currentTimeMillis()
    thread { runCatching { Update.check() }.onSuccess { u -> runOnUiThread { if (!isDestroyed) { if (percent == null) { update = u; if (!picking) show() }; if (tell) { if (u == null) notice("Masz najnowszą wersję") else news() } } } }
      .onFailure { checked = 0; if (tell) notice("Nie można sprawdzić aktualizacji") } }
  }
  private fun news() { val u = update ?: return; if (percent != null) return
    sheet("FH odtwarzacz ${u.version}") { note("Masz wersję ${BuildConfig.VERSION_NAME}. Do pobrania ${Library.size(u.size)}."); note(u.notes, TEXT); button(if (apk == null) "Pobierz i zainstaluj" else "Zainstaluj") { install() } } }
  /** Pobiera, sprawdza i otwiera instalator. Za pierwszym razem Android prosi o zgodę na instalowanie. */
  private fun install() {
    val u = update ?: return
    if (!packageManager.canRequestPackageInstalls()) { waiting = true; notice("Włącz zgodę i wróć do aplikacji"); runCatching { startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))) }; return }
    if (percent != null) return
    percent = 0; show()
    thread {
      val result = runCatching { u.load(File(cacheDir, "update")) { p -> if (p != percent) runOnUiThread { if (percent != null && !isDestroyed) { percent = p; if (!picking) show() } } } }
      runOnUiThread { if (isDestroyed) return@runOnUiThread
        percent = null; show()
        result.onSuccess { f -> apk = f; val uri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.files", f)
          runCatching { startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }.onFailure { notice("Nie można otworzyć instalatora") } }
          .onFailure { notice("Nie pobrano aktualizacji: ${it.message}") }
      }
    }
  }
  private var checked = 0L; private var waiting = false

  private fun show(done: () -> Unit = {}) {
    val list = if (tab == 1 && album == null && !searching) names().map { n -> val own = items(n); val found = videos.filter { it.uri.toString() in own }; Item.Album(n, found.size, found.firstOrNull()?.uri) } + Item.Add
    else {
      val found = visible(); val out = ArrayList<Item>()
      if (tab == 0 && !searching && !picking) update?.let { out += Item.News(it, percent) }
      val plain = out.size
      if (tab == 0 && kind == 0 && !searching && !picking) videos.find { it.uri.toString() == prefs.getString("last", null) }?.let { v -> val p = position(v); if (p > 5000 && p < v.duration && player.current == null) out += Item.Resume(v, p) }
      found.mapTo(out) { clip(it) }
      if (out.size == plain) when {
        !allowed && !loaded -> out += Item.Empty(R.drawable.i_film, "Zezwól na dostęp do filmów, żeby pokazać je tutaj", "Zezwól")
        !loaded -> {}
        searching -> out += Item.Empty(R.drawable.i_search, "Nie ma filmu o takiej nazwie", null)
        tab == 2 -> out += Item.Empty(R.drawable.i_heart, "Dotknij serca w odtwarzaczu, a film pojawi się tutaj", null)
        album != null -> out += Item.Empty(R.drawable.i_playlist, "Playlista jest pusta. Przytrzymaj film, aby go dodać", null)
        kind == GIF && checkSelfPermission(images) != PackageManager.PERMISSION_GRANTED -> out += Item.Empty(R.drawable.i_film, "Zezwól na dostęp do zdjęć, żeby pokazać tutaj GIF-y", "Zezwól")
        kind > 0 && videos.isNotEmpty() -> out += Item.Empty(R.drawable.i_film, listOf("", "Nie masz filmów MP4", "Nie masz GIF-ów w telefonie", "Nie masz filmów w innych formatach, np. MKV lub WebM", "Tutaj pojawią się filmy pobrane w tej aplikacji")[kind], null)
        else -> out += Item.Empty(R.drawable.i_film, "Na telefonie nie ma jeszcze filmów", "Dodaj z linku")
      }
      out
    }
    val atTop = scrolled <= dp(8)
    library.submitList(list) { if (atTop) grid.scrollToPosition(0); grid.post { shrink() }; done() }
  }
  private fun find(on: Boolean) {
    searching = on; heads()
    val keys = getSystemService(InputMethodManager::class.java)
    if (on) { search.setText(""); search.requestFocus(); search.post { keys.showSoftInput(search, 0) } } else { keys.hideSoftInputFromWindow(search.windowToken, 0); search.clearFocus() }
    show()
  }

  private fun tap(x: Item) { when (x) {
    is Item.Resume -> player.open(x.video, videos.filter { it.kind != GIF })
    is Item.Clip -> if (picking) mark(x.video) else {
      getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(root.windowToken, 0); val (gifs, films) = visible().partition { it.kind == GIF }
      if (x.video.kind == GIF) { player.exo.pause(); gif.open(x.video, gifs) } else player.open(x.video, films)
    }
    is Item.News -> news()
    is Item.Album -> go(1, x.name)
    is Item.Add -> newPlaylist(null)
    is Item.Empty -> if (x.action == "Zezwól") {
      val gifs = allowed || loaded; val permission = if (gifs) images else permission
      if (prefs.getBoolean(if (gifs) "asked2" else "asked", false) && !shouldShowRequestPermissionRationale(permission)) startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
      else requestPermissions(arrayOf(permission), if (gifs) 3 else 1)
    } else linkSheet()
  } }
  private fun hold(x: Item) { when (x) {
    is Item.Album -> playlistMenu(x.name)
    is Item.Clip -> if (picking) mark(x.video) else filmMenu(x.video)
    is Item.Resume -> filmMenu(x.video)
    else -> {}
  } }
  private fun filmMenu(v: Video) = sheet(v.title) {
    val fav = v.uri.toString() in items(FAV)
    row(if (fav) R.drawable.i_heart_on else R.drawable.i_heart, if (fav) "Usuń z ulubionych" else "Dodaj do ulubionych") { it.close(); toggle(FAV, v) }
    row(R.drawable.i_playlist, "Dodaj do playlisty") { it.close(); addToPlaylist(v) }
    album?.takeIf { it != FAV }?.let { a -> row(R.drawable.i_close, "Usuń z tej playlisty") { it.close(); toggle(a, v) } }
    if (position(v) > 0) row(R.drawable.i_reload, "Zacznij od początku") { prefs.edit().remove("p:${v.uri}").apply(); it.close(); player.open(v, visible().filter { x -> x.kind != GIF }) }
    row(R.drawable.i_share, if (v.kind == GIF) "Wyślij GIF" else "Wyślij film") { it.close(); share(v) }
    if (v.kind != GIF) row(R.drawable.i_link, "Utwórz link") { it.close(); confirmLink(v) }
    row(R.drawable.i_select, "Zaznacz kilka") { it.close(); pick(true, v) }
    row(R.drawable.i_trash, "Usuń z telefonu", tint = DANGER) { it.close(); delete(listOf(v)) }
  }

  // ---- playlisty ----
  private fun saveNames(set: Set<String>) = prefs.edit().putStringSet("albums", set).apply()
  private fun askName(head: String, done: (String) -> Unit) = sheet(head) {
    val input = field("Nazwa", "")
    button("Zapisz") { val n = input.text.toString().trim(); if (n.isNotEmpty() && n !in names()) done(n) else notice("Wpisz nową nazwę") }
  }
  private fun newPlaylist(v: Video?) = askName("Nowa playlista") { saveNames(prefs.getStringSet("albums", emptySet())!! + it); if (v != null) toggle(it, v) else show() }
  private fun playlistMenu(name: String) = sheet(name) {
    fun start(mix: Boolean) { val own = items(name); val list = videos.filter { it.uri.toString() in own && it.kind != GIF }.let { if (mix) it.shuffled() else it }
      if (list.isEmpty()) notice("Playlista jest pusta") else player.open(list[0], list, true) }
    row(R.drawable.i_play, "Odtwórz wszystko") { it.close(); start(false) }
    row(R.drawable.i_shuffle, "Odtwórz losowo") { it.close(); start(true) }
    if (name != FAV) {
      val others = prefs.getStringSet("albums", emptySet())!! - name
      row(R.drawable.i_edit, "Zmień nazwę") { it.close(); askName("Zmień nazwę") { new ->
        prefs.edit().putStringSet("a:$new", items(name).toSet()).remove("a:$name").apply(); saveNames(others + new); if (album == name) go(1, new) else show() } }
      row(R.drawable.i_trash, "Usuń playlistę", tint = DANGER) { it.close(); sheet("Usunąć playlistę?") {
        note("Filmy z playlisty „$name” zostaną na telefonie."); button("Usuń playlistę") { saveNames(others); prefs.edit().remove("a:$name").apply(); if (album != null) go(1) else show() } } }
    }
  }
  fun toggle(name: String, v: Video) {
    if (v.size < 0) return notice("To działa tylko dla filmów z telefonu").let {}
    val set = items(name).toMutableSet(); val key = v.uri.toString(); val added = set.add(key); if (!added) set.remove(key)
    prefs.edit().putStringSet("a:$name", set).apply(); if (name == FAV) player.bounce()
    notice(if (added) "Dodano do: $name" else "Usunięto z: $name"); refresh()
  }
  private fun addAll(list: List<Video>) = sheet("Dodaj do playlisty") {
    names().forEach { n -> row(if (n == FAV) R.drawable.i_heart else R.drawable.i_playlist, n) { it.close(); prefs.edit().putStringSet("a:$n", items(n) + list.map { v -> v.uri.toString() }).apply(); pick(false); notice("Dodano do: $n") } }
  }
  fun addToPlaylist(v: Video) = sheet("Dodaj do playlisty") {
    names().forEach { n -> row(if (n == FAV) R.drawable.i_heart else R.drawable.i_playlist, n, toggle = v.uri.toString() in items(n)) { toggle(n, v); v.uri.toString() in items(n) } }
    row(R.drawable.i_plus, "Nowa playlista") { it.close(); newPlaylist(v) }
  }

  // ---- ustawienia ----
  private fun settings(film: Boolean = false): Sheet = sheet(if (film) "Odtwarzacz" else "Ustawienia") {
    fun cycle(icon: Int, name: String, key: String, def: Int, values: List<String>, after: () -> Unit = {}) =
      row(icon, name, values[opt(key, def)]) { val n = (opt(key, def) + 1) % values.size; prefs.edit().putInt(key, n).apply(); after(); values[n] }
    fun switch(icon: Int, name: String, key: String, def: Int) = row(icon, name, toggle = opt(key, def) == 1) { val n = 1 - opt(key, def); prefs.edit().putInt(key, n).apply(); n == 1 }
    if (!film) {
    cycle(R.drawable.i_grid, "Kolumny", "cols", 1, listOf("1", "2", "3")) { (grid.layoutManager as GridLayoutManager).spanCount = columns() }
    cycle(R.drawable.i_sort, "Sortowanie", "sort", 0, listOf("Najnowsze", "Nazwa", "Rozmiar")) { show() }
    row(R.drawable.i_drop, "Motyw", LOOKS[look]) { it.close(); looks() }
    row(R.drawable.i_play, "Odtwarzacz", "Zmień") { it.close(); settings(true) }
    row(R.drawable.i_reload, "Aktualizacje", BuildConfig.VERSION_NAME) { it.close(); notice("Sprawdzam aktualizacje"); checkUpdate(true) }
    return@sheet
    }
    cycle(R.drawable.i_skip, "Przewijanie", "skip", 1, Player.SKIPS.map { "$it s" })
    cycle(R.drawable.i_hold, "Przytrzymanie", "hold", 1, Player.HOLDS.map { Player.speedName(it) })
    cycle(R.drawable.i_speed, "Domyślna prędkość", "speed", 2, Player.SPEEDS.map { Player.speedName(it) }) { player.speed = Player.SPEEDS[opt("speed", 2)] }
    switch(R.drawable.i_resume, "Wznawianie", "resume", 1)
    switch(R.drawable.i_pip, "Automatyczne okienko", "pip", 1)
    switch(R.drawable.i_repeat, "Powtarzanie", "loop", 0)
    switch(R.drawable.i_queue, "Następny film", "next", 0)
    switch(R.drawable.i_sun, "Gesty jasności i głośności", "swipe", 1)
  }

  private fun looks() = sheet("Motyw") {
    note("Szkło przepuszcza kolory filmów, AMOLED jest całkiem czarny, a Kolor dodaje wybrany akcent.")
    chips(LOOKS, look, 3) { restyle(it, opt("accent")) }
    if (look == COLOR) chips(listOf("Bursztyn", "Koral", "Mięta", "Błękit"), opt("accent") % 4) { restyle(COLOR, it) }
  }
  private fun restyle(l: Int, color: Int) { prefs.edit().putInt("look", l).putInt("accent", color).apply(); ui.postDelayed({ recreate() }, 220) }

  // ---- linki ----
  private fun incoming(i: Intent) {
    if (i.action == Intent.ACTION_SEND) i.getStringExtra(Intent.EXTRA_TEXT)?.let { linkSheet(it) }
    if (i.action == Intent.ACTION_VIEW) i.data?.let { root.post { player.open(Video(it, it.lastPathSegment ?: "film", -1), emptyList()) } }
  }
  private fun address(t: String?) = t?.let { Regex("https?://\\S+").find(it)?.value }
  private fun linkSheet(prefill: String? = null) {
    val clip = runCatching { getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text?.toString() }.getOrNull()
    sheet("Film z linku") {
      val input = field("Wklej link", address(prefill) ?: address(clip) ?: "")
      fun use(f: (String) -> Unit) = address(input.text.toString().trim().let { if ("://" in it || '.' !in it || ' ' in it) it else "https://$it" })?.let { close(); f(it) } ?: notice("To nie jest poprawny link").let {}
      row(R.drawable.i_play, "Odtwórz") { use { u -> web.resolve(u, false) } }
      row(R.drawable.i_download, "Pobierz") { use { u -> web.resolve(u, true) } }
      row(R.drawable.i_shield, "Przeglądarka bez reklam") { it.close(); web.browse(address(input.text.toString()) ?: "https://duckduckgo.com") }
    }
  }
  fun play(f: Film) = player.open(f)
  private fun send(text: String) = startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "Wyślij link"))
  fun share(v: Video) {
    if (v.size < 0) return send(v.uri.toString())
    if (v.kind == GIF) return share(listOf(v))
    val i = Intent(Intent.ACTION_SEND).setType("video/*").putExtra(Intent.EXTRA_STREAM, v.uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    i.clipData = ClipData.newRawUri("", v.uri); startActivity(Intent.createChooser(i, "Wyślij film"))
  }
  private fun share(list: List<Video>) {
    val uris = ArrayList(list.take(100).map { it.uri }); val type = if (list.all { it.kind == GIF }) "image/gif" else if (list.none { it.kind == GIF }) "video/*" else "*/*"
    val i = (if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0]) else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)).setType(type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    i.clipData = ClipData.newRawUri("", uris[0]).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }; startActivity(Intent.createChooser(i, "Wyślij"))
  }
  fun confirmLink(v: Video) {
    if (v.size > 1_000_000_000) { notice("Limit dla linku to 1 GB"); return }
    sheet("Utworzyć link?") { note("Film trafi na publiczny hosting Litterbox. Każdy, kto ma link, może go obejrzeć i pobrać. Plik znika po 72 godzinach."); button("Wyślij i utwórz link") { upload(v) } }
  }
  private fun upload(v: Video) = thread {
    notice("Wysyłanie 0%", true)
    runCatching {
      val b = "kino${System.currentTimeMillis()}"
      val c = URL("https://litterbox.catbox.moe/resources/internals/api.php").openConnection() as HttpURLConnection
      c.doOutput = true; c.requestMethod = "POST"; c.setChunkedStreamingMode(65536); c.connectTimeout = 20000
      c.setRequestProperty("Content-Type", "multipart/form-data; boundary=$b"); c.setRequestProperty("User-Agent", "FH-odtwarzacz")
      c.outputStream.use { out ->
        fun field(n: String, value: String) = out.write("--$b\r\nContent-Disposition: form-data; name=\"$n\"\r\n\r\n$value\r\n".toByteArray())
        field("reqtype", "fileupload"); field("time", "72h")
        val ext = v.name.substringAfterLast('.', "mp4").filter { it.isLetterOrDigit() }
        out.write("--$b\r\nContent-Disposition: form-data; name=\"fileToUpload\"; filename=\"film.$ext\"\r\nContent-Type: video/mp4\r\n\r\n".toByteArray())
        contentResolver.openInputStream(v.uri)!!.use { input ->
          val buffer = ByteArray(65536); var sent = 0L; var last = 0L
          while (true) { val n = input.read(buffer); if (n < 0) break; out.write(buffer, 0, n); sent += n
            val p = if (v.size > 0) sent * 100 / v.size else 0; if (p != last) { last = p; notice("Wysyłanie $p%", true) } }
        }
        out.write("\r\n--$b--\r\n".toByteArray())
      }
      c.inputStream.bufferedReader().readText().trim().also { check(it.startsWith("https://")) { "serwer odrzucił plik" } }
    }.onSuccess { url ->
      // Ładna strona z odtwarzaczem działa tylko, gdy w repozytorium włączono GitHub Pages.
      val page = BuildConfig.PAGE.isNotEmpty() && runCatching { (URL(BuildConfig.PAGE).openConnection() as HttpURLConnection).run { connectTimeout = 8000; readTimeout = 8000; responseCode == 200 } }.getOrDefault(false)
      notice("Link gotowy"); runOnUiThread { if (!isDestroyed) send(if (page) BuildConfig.PAGE + "#" + url else url) } }
      .onFailure { notice("Nie wysłano filmu: ${it.message}") }
  }

  // ---- system ----
  override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); incoming(intent) }
  override fun onResume() { super.onResume(); reload(); checkUpdate(); if (waiting) { waiting = false; if (packageManager.canRequestPackageInstalls()) install() } }
  override fun onRequestPermissionsResult(code: Int, p: Array<out String>, r: IntArray) { if (code == 1) { prefs.edit().putBoolean("asked", true).apply(); show(); reload() }; if (code == 3) { prefs.edit().putBoolean("asked2", true).apply(); show(); reload() } }
  override fun onUserLeaveHint() { if (opt("pip", 1) == 1 && player.exo.isPlaying) player.pip() }
  override fun onPictureInPictureModeChanged(on: Boolean, c: Configuration) { super.onPictureInPictureModeChanged(on, c); pill.visibility = View.GONE; player.pipChanged(on) }
  override fun onStop() { super.onStop(); player.savePosition(); player.exo.pause() }
  override fun onDestroy() { super.onDestroy(); if (isFinishing) Loader.listener = null; ui.removeCallbacksAndMessages(null); library.thumbs.stop(); web.close(); player.release() }
  @Deprecated("Deprecated in Java")
  override fun onBackPressed() {
    when {
      player.full -> player.minimize()
      web.back() -> {}
      gif.shown -> gif.close()
      picking -> pick(false)
      searching -> find(false)
      album != null -> go(1)
      tab != 0 -> go(0)
      else -> @Suppress("DEPRECATION") super.onBackPressed()
    }
  }
}
