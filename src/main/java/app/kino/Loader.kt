package app.kino

import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.media.*
import android.net.Uri
import android.os.*
import android.provider.MediaStore
import android.webkit.CookieManager
import androidx.media3.common.util.UnstableApi
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.thread

/** Połączenia z przekierowaniami także między http i https, z ciasteczkami strony. */
object Net {
  class Status(val code: Int) : IOException("serwer odmówił (błąd $code)")
  fun open(address: String, headers: Map<String, String>, range: String? = null): HttpURLConnection {
    var url = address
    repeat(8) {
      val c = URL(url).openConnection() as HttpURLConnection
      c.connectTimeout = 15000; c.readTimeout = 25000; c.instanceFollowRedirects = false
      headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
      runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()?.let { c.setRequestProperty("Cookie", it) }
      range?.let { c.setRequestProperty("Range", it) }
      val code = c.responseCode
      if (code in 300..399 && c.getHeaderField("Location") != null) { url = URL(URL(url), c.getHeaderField("Location")).toString(); c.disconnect() }
      else if (code >= 400) { c.disconnect(); throw Status(code) } else return c
    }
    throw IOException("za dużo przekierowań")
  }
  /** Lista m3u8 razem z adresem po przekierowaniach (od niego liczą się adresy części). */
  fun playlist(url: String, headers: Map<String, String>): Hls.Playlist {
    val c = open(url, headers); val text = c.inputStream.use { it.readNBytesLimited(8_000_000) }.toString(Charsets.UTF_8)
    return Hls.parse(text, c.url.toString())
  }
  private fun java.io.InputStream.readNBytesLimited(max: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream(); val b = ByteArray(16384)
    while (out.size() < max) { val n = read(b); if (n < 0) break; out.write(b, 0, n) }
    return out.toByteArray()
  }
}

class Job(val name: String, val choice: Choice, val duration: Long) {
  @Volatile var percent = 0; @Volatile var stopped = false; val bytes = AtomicLong(); val started = System.currentTimeMillis()
  val text get() = "$percent% · ${bytes.get() / 1_000_000} MB"
}

/** Pobieranie w tle: działa dalej po wyjściu z aplikacji i pokazuje postęp w powiadomieniu. */
@UnstableApi
class Loader : Service() {
  companion object {
    @Volatile var current: Job? = null; private set
    val waiting = java.util.concurrent.LinkedBlockingDeque<Job>()
    /** Wołane na głównym wątku: (komunikat albo null, czy przybył nowy plik). */
    var listener: ((String?, Boolean) -> Unit)? = null
    private val ui = Handler(Looper.getMainLooper())
    private fun tell(s: String?, done: Boolean = false) { ui.post { listener?.invoke(s, done) } }
    fun start(c: Context, job: Job) { waiting += job; c.startForegroundService(Intent(c, Loader::class.java)) }
    fun stop(job: Job) { job.stopped = true; waiting.remove(job); tell(null) }
  }
  private var worker: Thread? = null
  override fun onBind(i: Intent?) = null
  override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
    if (i?.action == "stop") current?.let { stop(it) }
    show(); if (worker == null && waiting.isNotEmpty()) worker = thread(name = "loader") { loop() } else if (worker == null) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
    return START_NOT_STICKY
  }
  private fun show() {
    val m = getSystemService(NotificationManager::class.java); m.createNotificationChannel(NotificationChannel("load", "Pobieranie", NotificationManager.IMPORTANCE_LOW))
    val open = PendingIntent.getActivity(this, 0, Intent(this, Main::class.java), PendingIntent.FLAG_IMMUTABLE)
    val stop = PendingIntent.getService(this, 1, Intent(this, Loader::class.java).setAction("stop"), PendingIntent.FLAG_IMMUTABLE)
    val j = current ?: waiting.peek()
    val n = Notification.Builder(this, "load").setSmallIcon(R.drawable.i_download).setContentTitle(j?.name ?: "Pobieranie").setContentText(j?.text ?: "").setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
      .setProgress(100, j?.percent ?: 0, (j?.percent ?: 0) == 0).addAction(Notification.Action.Builder(null, "Anuluj", stop).build()).build()
    startForeground(7, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
  }
  private fun loop() {
    val lock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "kino:pobieranie").apply { acquire(6 * 3_600_000L) }
    while (true) {
      val job = waiting.poll() ?: break
      if (job.stopped) continue
      current = job; update(job, true)
      runCatching { if (job.choice.hls) stream(job) else file(job) }
        .onSuccess { tell("Zapisano: ${job.name}", true) }
        .onFailure { e -> android.util.Log.w("Kino", "pobieranie", e); tell(if (job.stopped) "Anulowano pobieranie" else "Nie pobrano: ${reason(e)}") }
      current = null
    }
    runCatching { lock.release() }
    ui.post { worker = null; if (waiting.isEmpty()) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() } else worker = thread(name = "loader") { loop() }; tell(null) }
  }
  private fun reason(e: Throwable) = when {
    generateSequence(e) { it.cause }.any { "ENOSPC" in (it.message ?: "") } -> "brakuje miejsca w telefonie"
    e is java.net.UnknownHostException || e is java.net.ConnectException || e is java.net.SocketTimeoutException -> "brak połączenia z serwerem"
    else -> e.message ?: "nieznany błąd"
  }
  private var shownAt = 0L
  private fun update(j: Job, now: Boolean = false) {
    val t = System.currentTimeMillis(); if (!now && t - shownAt < 700) return
    shownAt = t; ui.post { if (current === j) { show(); listener?.invoke(null, false) } }
  }

  // ---- transmisja HLS ----
  private fun stream(job: Job) {
    val c = job.choice; var list = Net.playlist(c.url, c.headers); var sound = c.audio
    if (list.variants.isNotEmpty()) { // adres główny: wybierz wersję o żądanej wysokości albo najlepszą
      val v = list.variants.firstOrNull { it.height == c.height } ?: list.variants.maxBy { it.bitrate }; sound = v.audio; list = Net.playlist(v.url, c.headers)
    }
    check(list.segments.isNotEmpty()) { "transmisja jest pusta" }
    check(list.ended) { "to transmisja na żywo, która jeszcze trwa" }
    val video = Hls.main(list.segments); val lists = if (sound == null) listOf(video) else listOf(video, Hls.main(Net.playlist(sound, c.headers).segments))
    val total = lists.sumOf { it.size }; val ready = AtomicLong(); val keys = ConcurrentHashMap<String, ByteArray>()
    val pool = Executors.newFixedThreadPool(5)
    try {
      record(job.name, "mp4", "video/mp4") { out ->
        Remux(out, pool) { s -> part(job, s, c.headers, keys).also { if (s.duration > 0 || s.init != null) { job.percent = (ready.incrementAndGet() * 100 / total).toInt().coerceAtMost(99); update(job) } } }.run(lists)
      }
    } finally { pool.shutdownNow() }
  }
  private fun part(job: Job, s: Hls.Segment, headers: Map<String, String>, keys: MutableMap<String, ByteArray>): ByteArray {
    val raw = get(job, s.url, headers, s.range); job.bytes.addAndGet(raw.size.toLong()); val k = s.key ?: return raw
    val key = synchronized(keys) { keys.getOrPut(k.url) { get(job, k.url, headers, null) } }; check(key.size == 16) { "nieprawidłowy klucz transmisji" }
    val iv = k.iv ?: ByteBuffer.allocate(16).putLong(0).putLong(s.number).array()
    return Cipher.getInstance("AES/CBC/PKCS5Padding").run { init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv)); doFinal(raw) }
  }
  private fun get(job: Job, url: String, headers: Map<String, String>, range: Hls.Range?): ByteArray {
    var wait = 500L
    repeat(5) { n ->
      check(!job.stopped) { "anulowano" }
      try {
        val c = Net.open(url, headers, range?.let { "bytes=${it.from}-${it.from + it.length - 1}" }); val all = c.contentLengthLong
        val b = c.inputStream.use { it.readBytes() }
        if (all >= 0 && c.contentEncoding == null && b.size.toLong() != all) throw IOException("przerwane połączenie")
        return if (range != null && c.responseCode == 200) b.copyOfRange(range.from.toInt(), (range.from + range.length).toInt()) else b
      } catch (e: IOException) {
        if (n == 4 || (e is Net.Status && e.code in listOf(401, 404, 410))) throw e
        Thread.sleep(wait); wait *= 2
      }
    }
    error("nieosiągalne")
  }

  // ---- zwykły plik, także obraz i dźwięk osobno ----
  private fun file(job: Job) {
    val c = job.choice; val dir = externalCacheDir ?: cacheDir; val temp = List(3) { File(dir, "dl$it-${System.nanoTime()}") }
    try {
      fun load(url: String, to: File, from: Int, share: Int) {
        var pos = 0L; var total = -1L; var fails = 0
        FileOutputStream(to).use { out ->
          while (total < 0 || pos < total) {
            check(!job.stopped) { "anulowano" }
            try {
              val con = Net.open(url, c.headers, "bytes=$pos-${pos + 9_999_999}"); val partial = con.responseCode == 206
              check(con.contentType?.startsWith("text/html") != true) { "to strona, a nie plik z filmem" }
              if (!partial && pos > 0) { out.channel.truncate(0); pos = 0 }
              total = if (partial) con.getHeaderField("Content-Range")?.substringAfter('/')?.toLongOrNull() ?: Long.MAX_VALUE else con.contentLengthLong.takeIf { it >= 0 } ?: Long.MAX_VALUE
              val before = pos
              con.inputStream.use { input -> val b = ByteArray(65536)
                while (true) { check(!job.stopped) { "anulowano" }; val n = input.read(b); if (n < 0) break; out.write(b, 0, n); pos += n; job.bytes.addAndGet(n.toLong())
                  if (total < Long.MAX_VALUE) job.percent = (from + pos * share / total).toInt().coerceAtMost(99); update(job) } }
              if (total == Long.MAX_VALUE && (!partial || pos == before)) return
              if (pos == before) throw IOException("serwer przerwał pobieranie"); fails = 0
            } catch (e: IOException) { if (++fails > 4 || (e is Net.Status && e.code in listOf(401, 403, 404, 410))) throw e; Thread.sleep(500L shl fails) }
          }
        }
      }
      load(c.url, temp[0], 0, if (c.audio == null) 100 else 90)
      if (c.audio != null) { load(c.audio, temp[1], 90, 9); merge(temp[0], temp[1], temp[2]) }
      val type = when (c.ext) { "m4a" -> "audio/mp4"; "webm" -> "video/webm"; "mkv" -> "video/x-matroska"; "mov" -> "video/quicktime"; else -> "video/mp4" }
      record(job.name, if (c.ext in listOf("m4a", "webm", "mkv", "mov")) c.ext else "mp4", type) { out -> temp[if (c.audio == null) 0 else 2].inputStream().use { it.copyTo(out) } }
    } finally { temp.forEach { it.delete() } }
  }

  /** Zapis do biblioteki telefonu; nieudany plik znika. */
  private fun record(title: String, ext: String, type: String, write: (FileOutputStream) -> Unit) {
    val audio = ext == "m4a"; val name = title.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ").replace(Regex("\\s+"), " ").trim().take(90).ifEmpty { "Film" }
    val uri: Uri = contentResolver.insert(if (audio) MediaStore.Audio.Media.EXTERNAL_CONTENT_URI else MediaStore.Video.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
      put("_display_name", "$name.$ext"); put("mime_type", type); put("relative_path", if (audio) "Music/FH odtwarzacz" else "Movies/FH odtwarzacz"); put("is_pending", 1)
    }) ?: throw IOException("nie można utworzyć pliku")
    try {
      contentResolver.openFileDescriptor(uri, "rw")!!.use { fd -> FileOutputStream(fd.fileDescriptor).use(write) }
      contentResolver.update(uri, ContentValues().apply { put("is_pending", 0) }, null, null)
    } catch (e: Throwable) { runCatching { contentResolver.delete(uri, null, null) }; throw e }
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
}
