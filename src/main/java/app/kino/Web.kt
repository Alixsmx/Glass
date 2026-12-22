package app.kino

import android.app.AlertDialog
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
        if (!app.isFinishing) { if (list.isEmpty()) browse(page, download) else pick(page, title, list, download) }
      } }.onFailure { app.runOnUiThread { if (!app.isFinishing) browse(page, download) }; toast("Otwieram stronę: ${it.message}") }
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

  private fun browse(page: String, download: Boolean) {
    val found = linkedSetOf<String>()
    val view = WebView(app)
    view.settings.javaScriptEnabled = true; view.settings.domStorageEnabled = true
    view.webViewClient = object : WebViewClient() {
      override fun shouldInterceptRequest(v: WebView, request: WebResourceRequest): WebResourceResponse? {
        val url = request.url.toString()
        if (MEDIA.containsMatchIn(url)) synchronized(found) { found.add(url) }
        return null
      }
    }
    val holder = FrameLayout(app).apply { addView(view, -1, (resources.displayMetrics.heightPixels * 0.6).toInt()) }
    val dialog = AlertDialog.Builder(app).setTitle("Włącz film na stronie, potem „Użyj”").setView(holder)
      .setPositiveButton("Użyj", null).setNegativeButton("Zamknij", null).create()
    dialog.setOnDismissListener { view.destroy() }
    dialog.show()
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
      val list = synchronized(found) { found.toList() }.mapIndexed { n, u -> choice(u, n + 1, page) }
      if (list.isEmpty()) toast("Jeszcze nie wykryto filmu. Uruchom go na stronie.")
      else { val title = view.title ?: "film"; dialog.dismiss(); pick(page, title, list, download) }
    }
    view.loadUrl(page)
  }

  private fun pick(page: String, title: String, list: List<Choice>, download: Boolean) {
    fun go(c: Choice) = if (download) download(title, c) else app.playLink(page, title, c.url, c.audio, c.referer)
    if (list.size == 1) return go(list[0])
    AlertDialog.Builder(app).setTitle(if (download) "Jakość pobierania" else "Jakość")
      .setItems(list.map { it.label }.toTypedArray()) { _, i -> go(list[i]) }.show()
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
