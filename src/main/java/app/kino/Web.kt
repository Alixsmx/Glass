package app.kino

import android.app.AlertDialog
import android.app.Dialog
import android.graphics.Color
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.content.ContentValues
import android.media.*
import android.provider.MediaStore
import android.webkit.*
import android.widget.FrameLayout
import android.widget.Toast
import org.schabi.newpipe.extractor.MediaFormat as Format
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.stream.StreamInfo
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import kotlin.concurrent.thread

private const val AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"

private class Choice(val label: String, val url: String, val audio: String? = null, val ext: String = "mp4", val referer: String? = null)

private val MEDIA = Regex("\\.(mp4|m4v|webm|mkv|mov|m3u8|mpd)(\\?|$)", RegexOption.IGNORE_CASE)

private fun choice(url: String, number: Int, referer: String?): Choice {
  val file = url.substringBefore('?').substringAfterLast('/')
  val ext = file.substringAfterLast('.', "mp4").lowercase()
  return Choice("$number. ${ext.uppercase()} – ${file.takeLast(40)}", url, ext = ext, referer = referer)
}

private val ADS = listOf("doubleclick.net", "googlesyndication.com", "googleadservices.com", "google-analytics.com", "adservice.google.com",
  "amazon-adsystem.com", "adnxs.com", "taboola.com", "outbrain.com", "popads.net", "popcash.net", "propellerads.com", "onclickads.net",
  "exoclick.com", "exosrv.com", "juicyads.com", "adsterra.com", "hilltopads.net", "mgid.com", "criteo.com", "criteo.net", "pubmatic.com",
  "rubiconproject.com", "openx.net", "scorecardresearch.com", "adform.net", "smartadserver.com", "trafficjunky.net", "monetag.com",
  "highperformanceformat.com", "imasdk.googleapis.com")

private fun isAd(url: String): Boolean {
  val host = android.net.Uri.parse(url).host ?: return false
  return ADS.any { host == it || host.endsWith(".$it") }
}

private const val SCAN = """(function(){var a=[];document.querySelectorAll('video,video source').forEach(function(v){a.push(v.currentSrc||v.src||'')});performance.getEntriesByType('resource').forEach(function(e){if(/\.(mp4|m3u8|webm|mpd)(\?|$)/i.test(e.name))a.push(e.name)});return a})()"""
private const val HIDE = """(function(){if(window.kg)return;window.kg=1;var s=document.createElement('style');s.textContent='.adsbygoogle,ins.adsbygoogle,[id^="google_ads"],[id^="div-gpt-ad"],iframe[src*="doubleclick"],.ad-banner,.ad-container,.advertisement{display:none!important}';document.documentElement.appendChild(s)})()"""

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

class Web(private val app: Main) {
  init { NewPipe.init(Http) }

  private fun toast(s: String) = app.runOnUiThread { Toast.makeText(app, s, Toast.LENGTH_LONG).show() }

  fun resolve(page: String, download: Boolean) {
    toast("Sprawdzam link…")
    thread {
      runCatching {
        if (runCatching { NewPipe.getServiceByUrl(page) }.isFailure) {
          val urls = if (MEDIA.containsMatchIn(page)) listOf(page) else scan(page)
          page.substringBefore('?').trimEnd('/').substringAfterLast('/').ifEmpty { "film" } to
            urls.mapIndexed { n, u -> choice(u, n + 1, if (u == page) null else page) }
        } else {
          val info = StreamInfo.getInfo(page)
          val sound = info.audioStreams.filter { it.isUrl && it.format == Format.M4A }.maxByOrNull { it.averageBitrate }?.content
          val list = mutableListOf<Choice>()
          if (sound != null) info.videoOnlyStreams.filter { it.isUrl && it.format == Format.MPEG_4 && it.codec?.startsWith("avc") == true }
            .forEach { list += Choice(it.getResolution(), it.content, sound) }
          info.videoStreams.filter { it.isUrl && it.format == Format.MPEG_4 }.forEach { list += Choice(it.getResolution(), it.content) }
          val sorted = list.distinctBy { it.label }.sortedByDescending { it.label.substringBefore('p').toIntOrNull() ?: 0 }.toMutableList()
          if (sound != null && download) sorted += Choice("Tylko dźwięk (M4A)", sound, ext = "m4a")
          check(sorted.isNotEmpty()) { "Brak formatów do odtworzenia" }
          info.name to sorted.toList()
        }
      }.onSuccess { (title, list) -> app.runOnUiThread {
        if (!app.isFinishing) { if (list.isEmpty()) browse(page) else pick(page, title, list, download) }
      } }.onFailure { app.runOnUiThread { if (!app.isFinishing) browse(page) }; toast("Otwieram stronę: ${it.message}") }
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
      Regex("""["']((?:https?:)?//[^"'\s<>]+?\.(?:mp4|m3u8|webm|mpd)(?:\?[^"'\s<>]*)?)["']""").findAll(html)
    return tags.mapNotNull { runCatching { URL(c.url, it.groupValues[1]).toString() }.getOrNull() }
      .filter { it.startsWith("http") && MEDIA.containsMatchIn(it) }.distinct().take(20).toList()
  }

  fun browse(page: String) {
    val found = linkedSetOf<String>()
    var block = true
    var blocked = 0
    val dp = app.resources.displayMetrics.density
    val view = WebView(app)
    view.settings.apply { javaScriptEnabled = true; domStorageEnabled = true; setSupportMultipleWindows(true)
      useWideViewPort = true; loadWithOverviewMode = true; builtInZoomControls = true; displayZoomControls = false }
    CookieManager.getInstance().setAcceptThirdPartyCookies(view, true)
    fun add(url: String) { if (url.startsWith("http") && !isAd(url)) synchronized(found) { found.add(url) } }
    view.webViewClient = object : WebViewClient() {
      override fun shouldInterceptRequest(v: WebView, request: WebResourceRequest): WebResourceResponse? {
        val url = request.url.toString()
        if (block && !request.isForMainFrame && isAd(url)) { blocked++; return WebResourceResponse("text/plain", "utf-8", "".byteInputStream()) }
        val path = url.substringBefore('?').lowercase()
        val ranged = request.requestHeaders.keys.any { it.equals("Range", true) } && listOf(".ts", ".m4s", ".jpg", ".png").none { path.endsWith(it) }
        if (MEDIA.containsMatchIn(url) || ranged) add(url)
        return null
      }
      override fun shouldOverrideUrlLoading(v: WebView, request: WebResourceRequest): Boolean {
        val url = request.url.toString()
        return !url.startsWith("http") || (block && isAd(url))
      }
    }
    val progress = ProgressBar(app, null, android.R.attr.progressBarStyleHorizontal)
    view.webChromeClient = object : WebChromeClient() {
      override fun onProgressChanged(v: WebView, p: Int) { progress.progress = p; progress.visibility = if (p == 100) View.INVISIBLE else View.VISIBLE }
      override fun onCreateWindow(v: WebView, dialog: Boolean, gesture: Boolean, message: android.os.Message) = false
    }
    val dialog = Dialog(app, android.R.style.Theme_Material_NoActionBar)
    fun button(label: String, click: (TextView) -> Unit) = TextView(app).apply {
      text = label; textSize = 12f; gravity = Gravity.CENTER; setTextColor(Color.WHITE); setOnClickListener { click(this) }
    }
    val play = button("▶\nOdtwórz") { }
    val save = button("⬇\nPobierz") { }
    fun use(download: Boolean) {
      val urls = synchronized(found) { found.toList() }.sortedBy { if (it.substringBefore('?').endsWith(".mp4")) 0 else 1 }
      if (urls.isEmpty()) return toast("Najpierw włącz film na stronie")
      val title = view.title ?: "film"; val current = view.url ?: page
      dialog.dismiss(); pick(current, title, urls.mapIndexed { n, u -> choice(u, n + 1, current) }, download)
    }
    play.setOnClickListener { use(false) }; save.setOnClickListener { use(true) }
    val buttons = LinearLayout(app).apply {
      background = gradient(28 * dp, 0xFF2A2150.toInt(), 0xFF15151C.toInt(), 0xFF102E2C.toInt()).apply { setStroke(dp.toInt(), 0x40FFFFFF) }
      listOf(button("◀\nWstecz") { if (view.canGoBack()) view.goBack() else dialog.dismiss() }, button("⟳\nOdśwież") { view.reload() },
        button("🛡\nReklamy: stop") { block = !block; it.text = if (block) "🛡\nReklamy: stop" else "🛡\nWyłączony"; view.reload() },
        play, save, button("✕\nZamknij") { dialog.dismiss() }).forEach { addView(it, LinearLayout.LayoutParams(0, -1, 1f)) }
    }
    val layout = LinearLayout(app).apply {
      orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.BLACK)
      addView(progress, -1, (4 * dp).toInt()); addView(view, LinearLayout.LayoutParams(-1, 0, 1f))
      addView(buttons, LinearLayout.LayoutParams(-1, (64 * dp).toInt()).apply { val m = (8 * dp).toInt(); setMargins(m, m, m, m) })
    }
    val poll = object : Runnable {
      override fun run() {
        view.evaluateJavascript(SCAN) { result ->
          runCatching { val a = org.json.JSONArray(result); for (n in 0 until a.length()) add(a.optString(n)) }
        }
        if (block) view.evaluateJavascript(HIDE, null)
        val count = synchronized(found) { found.size }
        play.text = "▶\nOdtwórz ($count)"; save.text = "⬇\nPobierz ($count)"
        view.postDelayed(this, 1000)
      }
    }
    dialog.setContentView(layout)
    dialog.setOnKeyListener { _, key, event ->
      if (key == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP && view.canGoBack()) { view.goBack(); true } else false
    }
    dialog.setOnDismissListener { view.removeCallbacks(poll); view.destroy() }
    dialog.show()
    layout.alpha = 0f; layout.translationY = 120 * dp; layout.animate().alpha(1f).translationY(0f).setDuration(300).start()
    view.loadUrl(page); view.post(poll)
  }

  private fun pick(page: String, title: String, list: List<Choice>, download: Boolean) {
    fun go(c: Choice) = if (download) download(title, c) else app.playLink(page, title, c.url, c.audio, c.referer)
    if (list.size == 1) return go(list[0])
    app.sheet(if (download) "Jakość pobierania" else "Jakość", list.map { it.label }) { i -> go(list[i]); null }
  }

  private fun download(title: String, c: Choice) {
    if (c.url.substringBefore('?').let { it.endsWith(".m3u8") || it.endsWith(".mpd") }) return toast("Transmisji nie można pobrać")
    var cancelled = false
    val dialog = AlertDialog.Builder(app).setTitle("Pobieranie").setMessage("0%").setCancelable(false)
      .setNegativeButton("Anuluj") { _, _ -> cancelled = true }.show()
    dialog.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    thread {
      val temp = List(3) { File(app.cacheDir, "dl$it-${System.nanoTime()}") }
      runCatching {
        fun get(url: String, to: File, label: String) {
          val cookie = CookieManager.getInstance().getCookie(url)
          var pos = 0L; var total = -1L
          to.outputStream().use { out ->
            do {
              val con = URL(url).openConnection() as HttpURLConnection
              con.connectTimeout = 20000; con.readTimeout = 30000
              con.setRequestProperty("User-Agent", AGENT)
              c.referer?.let { con.setRequestProperty("Referer", it) }
              cookie?.let { con.setRequestProperty("Cookie", it) }
              con.setRequestProperty("Range", "bytes=$pos-${pos + 9_999_999}")
              check(con.responseCode == 200 || con.responseCode == 206) { "Błąd serwera ${con.responseCode}" }
              check(con.contentType?.startsWith("text/html") != true) { "To strona, a nie plik z filmem" }
              val partial = con.responseCode == 206
              total = if (partial) con.getHeaderField("Content-Range")?.substringAfter('/')?.toLongOrNull() ?: -1L else con.contentLengthLong
              val before = pos
              con.inputStream.use { input ->
                val buffer = ByteArray(65536); var shown = -1
                while (true) {
                  check(!cancelled) { "Anulowano" }
                  val n = input.read(buffer); if (n < 0) break
                  out.write(buffer, 0, n); pos += n
                  val percent = if (total > 0) (pos * 100 / total).toInt() else -1
                  if (percent != shown) { shown = percent; app.runOnUiThread { dialog.setMessage("$label $percent%") } }
                }
              }
              check(pos > before) { "Serwer przerwał pobieranie" }
            } while (partial && pos < total)
          }
        }
        get(c.url, temp[0], "Obraz")
        val result = if (c.audio == null) temp[0] else {
          get(c.audio, temp[1], "Dźwięk")
          app.runOnUiThread { dialog.setMessage("Łączenie…") }
          merge(temp[0], temp[1], temp[2]); temp[2]
        }
        save(result, title, c.ext)
      }.onSuccess { toast("Zapisano na telefonie w folderze KinoGlass"); app.runOnUiThread { app.reload() } }
        .onFailure { toast("Nie pobrano: ${it.message}") }
      temp.forEach { it.delete() }
      app.runOnUiThread { if (!app.isFinishing) dialog.dismiss() }
    }
  }

  private fun merge(video: File, audio: File, out: File) {
    val muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    val parts = listOf(video, audio).map { file ->
      val x = MediaExtractor().apply { setDataSource(file.path); selectTrack(0) }
      x to muxer.addTrack(x.getTrackFormat(0))
    }
    muxer.start()
    val buffer = ByteBuffer.allocate(8 shl 20)
    val info = MediaCodec.BufferInfo()
    parts.forEach { (x, track) ->
      while (true) {
        val size = x.readSampleData(buffer, 0); if (size < 0) break
        val key = if (x.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
        info.set(0, size, x.sampleTime, key)
        muxer.writeSampleData(track, buffer, info); x.advance()
      }
      x.release()
    }
    muxer.stop(); muxer.release()
  }

  private fun save(file: File, title: String, ext: String) {
    val audio = ext == "m4a"
    val type = when (ext) { "m4a" -> "audio/mp4"; "webm" -> "video/webm"; "mkv" -> "video/x-matroska"; else -> "video/mp4" }
    val name = title.substringBeforeLast(".$ext").replace(Regex("[\\\\/:*?\"<>|]"), "_").take(80)
    val values = ContentValues().apply {
      put("_display_name", "$name.${if (ext in listOf("m4a", "webm", "mkv")) ext else "mp4"}")
      put("mime_type", type)
      put("relative_path", if (audio) "Music/KinoGlass" else "Movies/KinoGlass")
      put("is_pending", 1)
    }
    val base = if (audio) MediaStore.Audio.Media.EXTERNAL_CONTENT_URI else MediaStore.Video.Media.EXTERNAL_CONTENT_URI
    val uri = app.contentResolver.insert(base, values)!!
    runCatching {
      app.contentResolver.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
      app.contentResolver.update(uri, ContentValues().apply { put("is_pending", 0) }, null, null)
    }.onFailure { app.contentResolver.delete(uri, null, null) }.getOrThrow()
  }
}
