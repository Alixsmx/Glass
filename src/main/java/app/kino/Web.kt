package app.kino

import android.annotation.SuppressLint
import android.graphics.Color
import android.view.*
import android.webkit.*
import android.widget.*
import androidx.media3.common.util.UnstableApi
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONArray
import org.schabi.newpipe.extractor.MediaFormat as Format
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.stream.StreamInfo
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

private const val AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"
private val TEXTS = Regex("\\.(vtt|srt)([?/]|$)", RegexOption.IGNORE_CASE); private val JUNK = Regex("thumb|sprite|storyboard|preview|seg|frag|chunk", RegexOption.IGNORE_CASE)
private val MEDIA = Regex("\\.(mp4|m4v|webm|mkv|mov|m3u8)([?/]|$)|m3u8", RegexOption.IGNORE_CASE)

private const val SCAN = """(function(){var a=[];document.querySelectorAll('video,video source').forEach(function(v){a.push(v.currentSrc||v.src||'')});performance.getEntriesByType('resource').forEach(function(e){if(/\.(mp4|webm|mkv)([?\/]|$)|m3u8/i.test(e.name))a.push(e.name)});return a})()"""
private const val TITLE = """(function(){var m=document.querySelector('meta[property="og:title"]');return (m&&m.content)||document.title||''})()"""

/** Listy filtrów: wbudowana kopia działa od razu, a świeże pobierają się w tle co 3 dni. */
class Shield(private val app: Main) {
  @Volatile private var engine = AdBlock(); private val ready = CountDownLatch(1)
  private val dir = File(app.filesDir, "filters")
  private val lists = listOf("easylist" to "https://easylist.to/easylist/easylist.txt", "easyprivacy" to "https://easylist.to/easylist/easyprivacy.txt",
    "polskie" to "https://raw.githubusercontent.com/MajkiIT/polish-ads-filter/master/polish-adblock-filters/adblock.txt",
    "ublock" to "https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/filters.txt",
    "okienka" to "https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/annoyances-others.txt")
  init { thread(priority = Thread.MIN_PRIORITY + 2) { runCatching { build() }; ready.countDown(); runCatching { if (update()) build() } } }
  private fun build() {
    val fresh = AdBlock(); val have = lists.map { File(dir, it.first) }
    if (!have[0].exists() || !have[1].exists()) app.assets.open("filters.txt").bufferedReader().use { fresh.read(it) }
    have.filter { it.exists() }.forEach { f -> f.bufferedReader().use { fresh.read(it) } }
    engine = fresh
  }
  private fun update(): Boolean {
    dir.mkdirs(); var any = false
    lists.forEach { (name, url) ->
      val to = File(dir, name); if (System.currentTimeMillis() - to.lastModified() < 3 * 86_400_000L) return@forEach
      runCatching {
        val c = URL(url).openConnection() as HttpURLConnection; c.connectTimeout = 15000; c.readTimeout = 30000
        check(c.responseCode == 200); val temp = File(dir, "$name.tmp"); c.inputStream.use { i -> temp.outputStream().use { i.copyTo(it) } }
        // Strona błędu zamiast listy nie może wyłączyć blokady.
        check(temp.length() > 5000 && temp.bufferedReader().useLines { l -> l.take(2000).count { "##" in it || it.startsWith("||") || '$' in it } > 5 })
        any = temp.renameTo(to) || any
      }
    }
    return any
  }
  private fun wait() = apply { ready.await(4, TimeUnit.SECONDS) }
  fun blocks(url: String, page: String, type: Int) = wait().engine.blocks(url, page, type)
  /** Dla głównego wątku: nigdy nie czeka. */
  fun quick(url: String, page: String, type: Int) = engine.blocks(url, page, type)
  fun hide(host: String, top: Boolean) = wait().engine.hide(host, top)
}

private object Http : Downloader() {
  override fun execute(request: Request): Response {
    val c = URL(request.url()).openConnection() as HttpURLConnection
    c.connectTimeout = 20000; c.readTimeout = 30000; c.requestMethod = request.httpMethod()
    c.setRequestProperty("User-Agent", AGENT)
    request.headers().forEach { (k, list) -> c.setRequestProperty(k, list.firstOrNull() ?: ""); list.drop(1).forEach { c.addRequestProperty(k, it) } }
    request.dataToSend()?.let { data -> c.doOutput = true; c.outputStream.use { it.write(data) } }
    val code = c.responseCode
    val body = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
    return Response(code, c.responseMessage, c.headerFields.filterKeys { it != null }, body, c.url.toString())
  }
}

@UnstableApi
class Web(private val app: Main) {
  init { NewPipe.init(Http) }
  private val shield = Shield(app); private val script = app.assets.open("shield.js").bufferedReader().use { it.readText() }
  private var web: WebView? = null; private val found = LinkedHashMap<String, Map<String, String>>(); private var layer: View? = null; private var done: WebChromeClient.CustomViewCallback? = null
  @Volatile private var host = ""; @Volatile private var on = true; @Volatile private var blocked = 0; @Volatile private var agent = AGENT
  val fullscreen get() = layer != null

  private val address = app.label("", 14f, TEXT, 1).apply { gravity = Gravity.CENTER; background = round(SURFACE, app.dpf(14f)); setPadding(app.dp(14), 0, app.dp(14), 0); press(this); setOnClickListener { ask() } }
  private val line = View(app).apply { pivotX = 0f; scaleX = 0f }
  private val holder = FrameLayout(app); private val head = FrameLayout(app)
  private val guard = app.icon(R.drawable.i_shield, "Blokada reklam", 12) { guardSheet() }
  private val count = app.label("", 10.5f, INK, 1).apply { gravity = Gravity.CENTER; visibility = View.GONE; minWidth = app.dp(16); setPadding(app.dp(4), 0, app.dp(4), 0) }
  private val play = app.icon(R.drawable.i_play, "Odtwórz w Kino", 12) { use(false) }; private val save = app.icon(R.drawable.i_download, "Pobierz", 12) { use(true) }
  private val bar = LinearLayout(app)
  private val column = LinearLayout(app)
  val view = FrameLayout(app)

  init {
    head.addView(address, box(-1, app.dp(40), Gravity.CENTER_VERTICAL, app.dp(12), 0, app.dp(12))); head.addView(line, box(-1, app.dp(2), Gravity.BOTTOM))
    bar.gravity = Gravity.CENTER
    listOf(app.icon(R.drawable.i_back, "Wstecz", 12) { if (web?.canGoBack() == true) web?.goBack() else close() }, app.icon(R.drawable.i_reload, "Odśwież", 12) { web?.reload() },
      FrameLayout(app).apply { addView(guard, box(-1, -1)); addView(count, box(-2, app.dp(16), Gravity.TOP or Gravity.CENTER_HORIZONTAL, app.dp(22), app.dp(5))) },
      play, save, app.icon(R.drawable.i_close, "Zamknij", 12) { close() }).forEach { bar.addView(it, LinearLayout.LayoutParams(0, app.dp(48), 1f)) }
    column.apply { orientation = LinearLayout.VERTICAL; addView(head, -1, app.dp(52)); addView(holder, LinearLayout.LayoutParams(-1, 0, 1f)); addView(bar, -1, -2) }
    view.apply { setBackgroundColor(BG); isClickable = true; visibility = View.GONE; addView(column, -1, -1) }
  }
  fun insets(l: Int, t: Int, r: Int, b: Int) { column.setPadding(l, t, r, b) }
  private fun toast(s: String, stay: Boolean = false) = app.notice(s, stay)
  private fun allowed(h: String) = h !in app.prefs.getStringSet("open", emptySet())!!
  private val texts = LinkedHashSet<String>()
  private fun media() = synchronized(found) { LinkedHashMap(found) }
  /** Zapamiętuje adres razem z nagłówkami, z którymi prosiła o niego sama strona. */
  private fun add(url: String, from: Map<String, String>? = null) {
    if (!url.startsWith("http") || shield.quick(url, host, AdBlock.MEDIA)) return
    val keep = from?.filterKeys { k -> listOf("Referer", "Origin", "Accept").any { it.equals(k, true) } }
    synchronized(found) { if (keep != null || url !in found) { if (url !in found && found.size >= 60) found.remove(found.keys.first()); found[url] = (keep ?: (web0?.let { mapOf("Referer" to it) } ?: emptyMap())) + ("User-Agent" to agent) } }
  }
  @Volatile private var web0: String? = null
  /** Nowa strona: osobne liczniki i lista filmów. */
  private fun enter(url: String) { val h = AdBlock.host(url); if (h != host) { host = h; on = allowed(AdBlock.base(h)) } }

  private fun state() {
    val n = media().size; play.alpha = if (n > 0) 1f else 0.35f; save.alpha = play.alpha; play.setColorFilter(if (n > 0) accent else TEXT)
    guard.setImageResource(if (on) R.drawable.i_shield else R.drawable.i_shield_off); guard.setColorFilter(if (on) TEXT else MUTED)
    count.visibility = if (on && blocked > 0) View.VISIBLE else View.GONE; count.text = if (blocked > 999) "999+" else "$blocked"; count.background = round(accent, app.dpf(8f)); line.setBackgroundColor(accent)
  }
  private val poll = object : Runnable { override fun run() {
    val w = web ?: return
    w.evaluateJavascript(SCAN) { r -> runCatching { val a = JSONArray(r); for (n in 0 until a.length()) add(a.optString(n)) } }
    state(); view.postDelayed(this, 1000)
  } }
  private fun guardSheet() = app.sheet("Blokada reklam") {
    val site = AdBlock.base(host)
    note(if (on) "Zablokowano na tej stronie: $blocked" else "Reklamy na tej stronie są dozwolone")
    row(R.drawable.i_shield, site.ifEmpty { "Ta strona" }, toggle = on) {
      on = !on; val set = app.prefs.getStringSet("open", emptySet())!!; app.prefs.edit().putStringSet("open", if (on) set - site else set + site).apply(); state(); web?.reload(); on
    }
  }
  private fun ask() = app.sheet("Adres lub wyszukiwanie") {
    val input = field("Wpisz adres albo frazę", web?.url ?: ""); input.setSelectAllOnFocus(true)
    button("Otwórz") { val q = input.text.toString().trim()
      if (q.isNotEmpty()) web?.loadUrl(if ("://" in q) q else if ('.' in q && ' ' !in q) "https://$q" else "https://duckduckgo.com/?q=" + java.net.URLEncoder.encode(q, "utf-8")) }
  }

  private fun type(r: WebResourceRequest): Int {
    fun h(n: String) = r.requestHeaders.entries.firstOrNull { it.key.equals(n, true) }?.value ?: ""
    val accept = h("Accept"); val ext = r.url.lastPathSegment?.substringAfterLast('.', "")?.lowercase()
    return when {
      h("Sec-Fetch-Dest") == "iframe" || accept.startsWith("text/html") -> AdBlock.FRAME
      accept.startsWith("text/css") -> AdBlock.STYLE
      accept.startsWith("image/") -> AdBlock.IMAGE
      h("X-Requested-With") == "XMLHttpRequest" -> AdBlock.XHR
      ext == "js" -> AdBlock.SCRIPT; ext in listOf("png", "jpg", "jpeg", "gif", "webp", "svg", "avif") -> AdBlock.IMAGE
      ext in listOf("woff", "woff2", "ttf", "otf") -> AdBlock.FONT; ext in listOf("mp4", "webm", "ts", "m4s") -> AdBlock.MEDIA; ext == "m3u8" || ext == "json" -> AdBlock.XHR
      else -> AdBlock.ANY
    }
  }
  private fun nothing(type: Int): WebResourceResponse {
    val (mime, body) = when (type) { AdBlock.FRAME -> "text/html" to "<script>parent.postMessage('kino-blocked','*')</script>"; AdBlock.STYLE -> "text/css" to ""; AdBlock.SCRIPT -> "application/javascript" to ""; else -> "text/plain" to "" }
    return WebResourceResponse(mime, "utf-8", 200, "OK", mapOf("Access-Control-Allow-Origin" to "*"), body.byteInputStream())
  }
  /** Wywoływane na wątku sieciowym WebView. */
  private fun filter(r: WebResourceRequest): WebResourceResponse? {
    val url = r.url.toString()
    if (r.isForMainFrame) { enter(url); return null }
    val kind = type(r)
    if (on && url.startsWith("http") && shield.blocks(url, host, kind)) { blocked++; return nothing(kind) }
    val path = url.substringBefore('?').lowercase()
    val ranged = r.requestHeaders.keys.any { it.equals("Range", true) } && listOf(".ts", ".m4s", ".jpg", ".png", ".js", ".woff2").none { path.endsWith(it) }
    if (TEXTS.containsMatchIn(url) && !JUNK.containsMatchIn(url)) synchronized(found) { if (texts.size < 12) texts += url }
    else if (MEDIA.containsMatchIn(url) || ranged) add(url, r.requestHeaders)
    return null
  }
  /** Przekierowanie na inną domenę bez dotknięcia ekranu to prawie zawsze reklama. */
  private fun hijack(url: String, gesture: Boolean, redirect: Boolean): Boolean {
    if (!on || host.isEmpty()) return false
    val other = AdBlock.base(AdBlock.host(url)) != AdBlock.base(host)
    return other && (shield.quick(url, host, AdBlock.POPUP) || shield.quick(url, host, AdBlock.FRAME) || (!gesture && !redirect))
  }
  @Suppress("unused") inner class Bridge {
    @JavascriptInterface fun css(host: String, top: Boolean): String? = if (on) shield.hide(host, top) else null
  }

  @SuppressLint("SetJavaScriptEnabled")
  private fun create() = WebView(app).apply {
    setBackgroundColor(BG)
    settings.apply { javaScriptEnabled = true; domStorageEnabled = true; setSupportMultipleWindows(true); javaScriptCanOpenWindowsAutomatically = false
      useWideViewPort = true; loadWithOverviewMode = true; builtInZoomControls = true; setGeolocationEnabled(false); displayZoomControls = false; allowFileAccess = false; allowContentAccess = false
      userAgentString = userAgentString.replace("; wv", "").replace(Regex("Version/\\S+ "), "") }
    agent = settings.userAgentString
    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
    addJavascriptInterface(Bridge(), "kinoShield")
    val early = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
    if (early) WebViewCompat.addDocumentStartJavaScript(this, script, setOf("*"))
    runCatching { ServiceWorkerController.getInstance().setServiceWorkerClient(object : ServiceWorkerClient() { override fun shouldInterceptRequest(r: WebResourceRequest) = filter(r) }) }
    webViewClient = object : WebViewClient() {
      override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest) = filter(r)
      override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
        val url = r.url.toString()
        if (!url.startsWith("http")) return true
        if (r.isForMainFrame && hijack(url, r.hasGesture(), r.isRedirect)) { blocked++; toast("Zablokowano przekierowanie"); return true }
        return false
      }
      override fun onPageStarted(v: WebView, url: String, icon: android.graphics.Bitmap?) {
        enter(url); web0 = url; blocked = 0; synchronized(found) { found.clear(); texts.clear() }; address.text = AdBlock.host(url).removePrefix("www."); state(); if (!early) v.evaluateJavascript(script, null)
      }
      override fun onRenderProcessGone(v: WebView, d: RenderProcessGoneDetail): Boolean { close(); toast("Strona przestała działać"); return true }
    }
    webChromeClient = object : WebChromeClient() {
      override fun onProgressChanged(v: WebView, p: Int) { line.animate().scaleX(p / 100f).setDuration(160).start(); fade(line, p < 100) }
      override fun onCreateWindow(v: WebView, dialog: Boolean, gesture: Boolean, message: android.os.Message): Boolean {
        val hit = v.hitTestResult; val link = hit.extra?.takeIf { hit.type == WebView.HitTestResult.SRC_ANCHOR_TYPE || hit.type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE }
        val probe = WebView(app); var used = false // sprawdza tylko adres nowego okna, niczego nie wczytuje
        fun decide(url: String) {
          if (used || url == "about:blank") return
          used = true; v.post { probe.destroy() }
          val same = AdBlock.base(AdBlock.host(url)) == AdBlock.base(host)
          if (url.startsWith("http") && (!on || (!shield.quick(url, host, AdBlock.POPUP) && (same || (gesture && link != null && AdBlock.host(link) == AdBlock.host(url)))))) web?.loadUrl(url)
          else { blocked++; toast("Zablokowano wyskakujące okno") }
        }
        probe.webViewClient = object : WebViewClient() {
          override fun shouldOverrideUrlLoading(w: WebView, r: WebResourceRequest): Boolean { decide(r.url.toString()); return true }
          override fun onPageStarted(w: WebView, url: String, icon: android.graphics.Bitmap?) { w.stopLoading(); decide(url) }
        }
        v.postDelayed({ if (!used) { used = true; probe.destroy() } }, 5000)
        (message.obj as WebView.WebViewTransport).webView = probe; message.sendToTarget(); return true
      }
      override fun onShowCustomView(v: View, c: CustomViewCallback) { layer = v; done = c; v.setBackgroundColor(Color.BLACK); view.addView(v, -1, -1); app.bars() }
      override fun onHideCustomView() { layer?.let { view.removeView(it) }; layer = null; done = null; app.bars() }
    }
  }

  fun browse(page: String) {
    if (web == null) web = create().also { holder.addView(it, -1, -1) }
    if (view.visibility != View.VISIBLE) fade(view, true, 60)
    synchronized(found) { found.clear(); texts.clear() }; host = ""; enter(page); address.text = host.removePrefix("www."); web?.loadUrl(page); view.removeCallbacks(poll); view.post(poll)
  }
  fun back(): Boolean {
    val w = web ?: return false
    if (layer != null) done?.onCustomViewHidden() ?: Unit else if (w.canGoBack()) w.goBack() else close()
    return true
  }
  /** Usuwa ciasteczka, pamięć stron i loginy zapisane w przeglądarce. */
  fun forget() { CookieManager.getInstance().removeAllCookies(null); CookieManager.getInstance().flush(); WebStorage.getInstance().deleteAllData(); WebView(app).run { clearCache(true); destroy() } }
  fun close() {
    val w = web ?: return
    web = null; layer?.let { view.removeView(it) }; layer = null; view.removeCallbacks(poll); fade(view, false, 60)
    holder.removeView(w); w.stopLoading(); w.destroy(); app.bars()
  }
  private fun use(download: Boolean) {
    val w = web ?: return; val links = media(); val subs = synchronized(found) { texts.withIndex().associate { "?${it.index}" to it.value } }
    if (links.isEmpty()) return toast("Najpierw włącz film na stronie")
    toast("Sprawdzam film", true); w.evaluateJavascript("document.querySelectorAll('video,audio').forEach(function(v){v.pause()})", null)
    val page = w.url ?: ""
    w.evaluateJavascript(TITLE) { t ->
      val name = runCatching { JSONArray("[$t]").getString(0) }.getOrNull()?.trim()?.ifEmpty { null } ?: "Film"
      thread { val films = Probe.films(links, name, page).map { it.copy(subs = subs) }; app.runOnUiThread { if (!app.isFinishing) { if (films.isEmpty()) toast("Nie znalazłem filmu. Włącz go na chwilę i spróbuj ponownie") else offer(films, download) } } }
    }
  }

  fun resolve(page: String, download: Boolean) {
    toast("Szukam filmu", true)
    thread {
      val films = runCatching {
        if (runCatching { NewPipe.getServiceByUrl(page) }.isFailure) {
          val urls = if (MEDIA.containsMatchIn(page)) listOf(page) else scan(page)
          Probe.films(urls.associateWith { if (it == page) mapOf("User-Agent" to AGENT) else mapOf("User-Agent" to AGENT, "Referer" to page) }, page.substringBefore('?').trimEnd('/').substringAfterLast('/').substringBeforeLast('.').ifEmpty { "Film" }, page)
        } else listOf(service(page))
      }.getOrDefault(emptyList())
      app.runOnUiThread { if (!app.isFinishing) { if (films.isEmpty()) { toast("Otwieram stronę. Włącz na niej film"); browse(page) } else offer(films, download) } }
    }
  }
  private fun service(page: String): Film {
    val info = StreamInfo.getInfo(page); val agent = mapOf("User-Agent" to AGENT); fun h(s: String?) = s?.substringBefore('p')?.toIntOrNull() ?: 0
    val sound = info.audioStreams.filter { it.isUrl && it.format == Format.M4A }.maxByOrNull { it.averageBitrate }
    val list = ArrayList<Choice>()
    if (sound != null) info.videoOnlyStreams.filter { it.isUrl && it.format == Format.MPEG_4 && it.codec?.startsWith("avc") == true }.forEach { list += Choice(it.content, h(it.getResolution()), sound.content, headers = agent, bitrate = it.bitrate.toLong()) }
    info.videoStreams.filter { it.isUrl && it.format == Format.MPEG_4 }.forEach { list += Choice(it.content, h(it.getResolution()), headers = agent) }
    val hls = info.hlsUrl?.takeIf { it.isNotEmpty() }?.let { Choice(it, hls = true, headers = agent) }
    val options = list.distinctBy { it.height }.sortedByDescending { it.height } + listOfNotNull(sound?.let { Choice(it.content, headers = agent, ext = "m4a") })
    check(options.isNotEmpty() || hls != null); val live = options.isEmpty()
    return Film(info.name, page, info.duration * 1000, options.ifEmpty { listOf(hls!!) }, if (live) hls else null, live, runCatching { captions(info) }.getOrDefault(emptyMap()))
  }
  /** Najpierw napisy autora, potem automatyczne, a na końcu tłumaczenie robione przez YouTube. */
  private fun captions(info: StreamInfo): Map<String, String> {
    val all = info.subtitles.filter { it.isUrl }.sortedBy { it.isAutoGenerated }; val base = all.firstOrNull { !it.isAutoGenerated && it.languageTag.startsWith("en") } ?: all.firstOrNull() ?: return emptyMap()
    return Subs.LANGS.associateWith { l -> all.firstOrNull { it.languageTag.substringBefore('-') == l }?.content ?: (base.content + "&tlang=$l") }
  }

  /** Jeden film: od razu odtwarza albo pokazuje jakość. Kilka różnych: najpierw wybór filmu. */
  private fun offer(films: List<Film>, download: Boolean) {
    app.quiet()
    if (films.size == 1) return if (download) save(films[0]) else app.play(films[0])
    app.sheet("Wybierz film") { films.forEach { f -> row(R.drawable.i_film, f.name, if (f.duration > 0) Player.clock(f.duration) else null) { it.close(); if (download) save(f) else app.play(f) } } }
  }
  fun save(film: Film) {
    if (film.live) return toast("To transmisja na żywo, można pobrać ją dopiero po zakończeniu")
    app.sheet("Pobierz film") {
      val input = field("Nazwa filmu", film.name)
      film.options.forEach { c ->
        val size = film.size(c)
        row(if (c.ext == "m4a") R.drawable.i_volume else R.drawable.i_download, c.label, if (size > 0) "ok. ${Library.size(size)}" else if (film.duration > 0) Player.clock(film.duration) else null) {
          it.close(); val job = Job(input.text.toString().trim().ifEmpty { film.name }, c, film.duration, film.page); val better = film.options.maxOf { x -> x.height }
          if (!film.weak(c)) app.load(job) else app.sheet("Słaba jakość") {
            note((if (c.height in 1..479) "Ten film ma tylko ${c.height}p, więc na dużym ekranie będzie nieostry." else "Ten film jest mocno skompresowany, więc obraz może być rozmyty.") + if (better > c.height) " Dostępna jest też wersja ${better}p." else " Lepszej wersji nie znalazłem.")
            button("Pobierz mimo to") { app.load(job) }
          }
        }
      }
    }
  }

  private fun scan(page: String): List<String> {
    val c = URL(page).openConnection() as HttpURLConnection
    c.connectTimeout = 20000; c.readTimeout = 20000; c.setRequestProperty("User-Agent", AGENT)
    val type = c.contentType ?: ""
    if (type.startsWith("video/") || type.startsWith("audio/") || type.contains("mpegurl")) { c.disconnect(); return listOf(page) }
    val html = c.inputStream.bufferedReader().use { reader ->
      val text = StringBuilder(); val part = CharArray(8192)
      while (text.length < 3_000_000) { val n = reader.read(part); if (n < 0) break; text.append(part, 0, n) }
      text.toString().replace("\\/", "/").replace("&amp;", "&")
    }
    val tags = Regex("""<(?:video|source)[^>]+src=["']([^"']+)""").findAll(html) +
      Regex("""og:video(?::secure_url|:url)?["'][^>]+content=["']([^"']+)""").findAll(html) +
      Regex("""["']((?:https?:)?//[^"'\s<>]+?\.(?:mp4|m3u8|webm)(?:\?[^"'\s<>]*)?)["']""").findAll(html)
    return tags.mapNotNull { runCatching { URL(c.url, it.groupValues[1]).toString() }.getOrNull() }
      .filter { it.startsWith("http") && MEDIA.containsMatchIn(it) }.distinct().take(20).toList()
  }
}
