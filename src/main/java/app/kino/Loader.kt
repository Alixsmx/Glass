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
import org.json.JSONArray
import org.json.JSONObject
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

/** Zadanie w kolejce. Zapisuje się na dysku, więc przetrwa zamknięcie aplikacji i przerwane połączenie. */
class Job(val name: String, var choice: Choice, val duration: Long, val page: String = "", val id: String = id(page, choice)) {
  @Volatile var state = WAIT; @Volatile var percent = 0; @Volatile var error = ""
  /** Prośba o przerwanie pracy; dalszy los zadania mówi state. */
  @Volatile var halt = false; val bytes = AtomicLong()
  val text get() = when (state) { RUN -> "$percent% · ${bytes.get() / 1_000_000} MB"; WAIT -> if (percent > 0) "Czeka · $percent%" else "Czeka"; PAUSE -> "Wstrzymano · $percent%"; else -> "Przerwane · $percent%" }
  fun json(): JSONObject = JSONObject().put("name", name).put("duration", duration).put("page", page).put("id", id).put("state", state).put("percent", percent).put("error", error).put("url", choice.url).put("height", choice.height)
    .put("audio", choice.audio ?: "").put("hls", choice.hls).put("bitrate", choice.bitrate).put("size", choice.size).put("ext", choice.ext).put("headers", JSONObject(choice.headers))
  companion object {
    const val WAIT = 0; const val RUN = 1; const val PAUSE = 2; const val FAIL = 3
    private fun id(page: String, c: Choice) = java.security.MessageDigest.getInstance("SHA-256").digest("${page.ifEmpty { c.url }}|${c.height}|${c.ext}|${c.hls}".toByteArray()).take(12).joinToString("") { "%02x".format(it) }
    fun read(o: JSONObject) = Job(o.getString("name"), o.getJSONObject("headers").let { h -> Choice(o.getString("url"), o.getInt("height"), o.getString("audio").ifEmpty { null }, o.getBoolean("hls"), h.keys().asSequence().associateWith { h.getString(it) }, o.getLong("bitrate"), o.getLong("size"), o.getString("ext")) },
      o.getLong("duration"), o.getString("page"), o.getString("id")).apply { state = o.getInt("state").let { if (it == RUN) WAIT else it }; percent = o.getInt("percent"); error = o.getString("error") }
  }
}

/** Zapis do biblioteki telefonu; nieudany plik znika. */
fun Context.saveMedia(title: String, ext: String, type: String, write: (FileOutputStream) -> Unit): Uri {
  val name = title.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ").replace(Regex("\\s+"), " ").trim().take(90).ifEmpty { "Film" }
  val (base, folder) = when (type.substringBefore('/')) { "audio" -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI to "Music"; "image" -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI to "Pictures"; else -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI to "Movies" }
  val uri = contentResolver.insert(base, ContentValues().apply { put("_display_name", "$name.$ext"); put("mime_type", type); put("relative_path", "$folder/FH odtwarzacz"); put("is_pending", 1) }) ?: throw IOException("nie można utworzyć pliku")
  try {
    contentResolver.openFileDescriptor(uri, "rw")!!.use { fd -> FileOutputStream(fd.fileDescriptor).use(write) }
    contentResolver.update(uri, ContentValues().apply { put("is_pending", 0) }, null, null); return uri
  } catch (e: Throwable) { runCatching { contentResolver.delete(uri, null, null) }; throw e }
}

/** Pobieranie w tle: działa dalej po wyjściu z aplikacji i pokazuje postęp w powiadomieniu. */
@UnstableApi
class Loader : Service() {
  companion object {
    /** Kolejność na liście jest kolejnością pobierania. */
    val jobs = java.util.concurrent.CopyOnWriteArrayList<Job>()
    val current get() = jobs.firstOrNull { it.state == Job.RUN }
    /** Wołane na głównym wątku: (komunikat albo null, czy przybył nowy plik). */
    var listener: ((String?, Boolean) -> Unit)? = null
    private val ui = Handler(Looper.getMainLooper()); private var restored = false
    private fun tell(s: String?, done: Boolean = false) { ui.post { listener?.invoke(s, done) } }
    private fun dir(c: Context) = File(c.filesDir, "load")
    @Synchronized private fun save(c: Context) = runCatching { dir(c).mkdirs(); val t = File(dir(c), "queue.tmp"); t.writeText(JSONArray(jobs.map { it.json() }).toString()); t.renameTo(File(dir(c), "queue.json")) }
    /** Po starcie aplikacji wraca do kolejki przerwanej razem z nią. */
    fun restore(c: Context) {
      if (restored) return; restored = true
      runCatching { val a = JSONArray(File(dir(c), "queue.json").readText()); for (i in 0 until a.length()) jobs += Job.read(a.getJSONObject(i)) }
      dir(c).listFiles()?.filter { f -> f.isDirectory && jobs.none { it.id == f.name } }?.forEach { it.deleteRecursively() }
      if (jobs.any { it.state == Job.WAIT }) runCatching { go(c) }
    }
    private fun go(c: Context) { c.startForegroundService(Intent(c, Loader::class.java)) }
    /** Ten sam film dodany ponownie rusza od miejsca, w którym stanął, ale ze świeżym linkiem. */
    fun start(c: Context, job: Job) {
      val old = jobs.firstOrNull { it.id == job.id }
      if (old == null) jobs += job else if (old.state != Job.RUN) { old.choice = job.choice; old.state = Job.WAIT }
      save(c); go(c)
    }
    fun resume(c: Context, job: Job) { job.state = Job.WAIT; save(c); go(c); tell(null) }
    fun pause(c: Context, job: Job) { val run = job.state == Job.RUN; job.halt = run; job.state = Job.PAUSE; save(c); tell(null) }
    fun cancel(c: Context, job: Job) { val run = job.state == Job.RUN; job.halt = true; jobs.remove(job); save(c); if (!run) File(dir(c), job.id).deleteRecursively(); tell(null) }
    /** by = -1 wyżej, 1 niżej. */
    fun move(c: Context, job: Job, by: Int) = synchronized(jobs) { val i = jobs.indexOf(job); val to = i + by; if (i >= 0 && to in jobs.indices) { jobs.remove(job); jobs.add(to, job); save(c) } }
    /** Przerywa bieżące pobieranie i zaczyna to; tamto poczeka i ruszy dalej ze swojego miejsca. */
    fun first(c: Context, job: Job) { synchronized(jobs) { jobs.remove(job); jobs.add(0, job) }; current?.takeIf { it !== job }?.let { it.halt = true; it.state = Job.WAIT }; resume(c, job) }
  }
  private var worker: Thread? = null
  private fun next() = jobs.firstOrNull { it.state == Job.WAIT }
  override fun onBind(i: Intent?) = null
  override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
    if (i?.action == "pause") current?.let { pause(this, it) }
    show(); if (worker == null && next() != null) worker = thread(name = "loader") { loop() } else if (worker == null) end()
    return START_NOT_STICKY
  }
  private fun end() { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
  private fun show() {
    val m = getSystemService(NotificationManager::class.java); m.createNotificationChannel(NotificationChannel("load", "Pobieranie", NotificationManager.IMPORTANCE_LOW))
    val open = PendingIntent.getActivity(this, 0, Intent(this, Main::class.java), PendingIntent.FLAG_IMMUTABLE)
    val stop = PendingIntent.getService(this, 1, Intent(this, Loader::class.java).setAction("pause"), PendingIntent.FLAG_IMMUTABLE)
    val j = current ?: next()
    val n = Notification.Builder(this, "load").setSmallIcon(R.drawable.i_download).setContentTitle(j?.name ?: "Pobieranie").setContentText(j?.text ?: "").setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true).setVisibility(Notification.VISIBILITY_PRIVATE)
      .setProgress(100, j?.percent ?: 0, (j?.percent ?: 0) == 0).addAction(Notification.Action.Builder(null, "Wstrzymaj", stop).build()).build()
    startForeground(7, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
  }
  private fun loop() {
    val lock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "kino:pobieranie").apply { acquire(6 * 3_600_000L) }
    while (true) {
      val job = next() ?: break; val box = File(dir(this), job.id)
      job.halt = false; job.state = Job.RUN; job.bytes.set(0); save(this); update(job, true)
      try {
        box.mkdirs(); val uri = if (job.choice.hls) stream(job, box) else file(job, box)
        jobs.remove(job); box.deleteRecursively()
        val size = runCatching { contentResolver.openFileDescriptor(uri, "r")!!.use { it.statSize } }.getOrDefault(job.bytes.get())
        History.add(this, History.Entry(job.name, uri.toString(), AdBlock.host(job.page.ifEmpty { job.choice.url }).removePrefix("www."), job.choice.label, size, System.currentTimeMillis()))
        tell("Zapisano: ${job.name}", true)
      } catch (e: Throwable) {
        android.util.Log.w("Kino", "pobieranie: ${e.javaClass.simpleName}") // bez adresu filmu w dzienniku systemu
        if (job !in jobs) { box.deleteRecursively(); tell("Anulowano pobieranie") }
        else if (job.halt) tell(null)
        else { job.state = Job.FAIL; job.error = reason(e); tell("Przerwano pobieranie: ${job.error}") }
      }
      save(this)
    }
    runCatching { lock.release() }
    ui.post { worker = null; if (next() == null) end() else worker = thread(name = "loader") { loop() }; tell(null) }
  }
  private fun reason(e: Throwable) = when {
    generateSequence(e) { it.cause }.any { "ENOSPC" in (it.message ?: "") } -> "brakuje miejsca w telefonie"
    e is Net.Status && e.code in listOf(401, 403, 404, 410) -> "link wygasł (błąd ${e.code}). Otwórz film na stronie i pobierz jeszcze raz, a ruszy od tego miejsca"
    e is java.net.UnknownHostException || e is java.net.ConnectException || e is java.net.SocketException || e is java.net.SocketTimeoutException -> "brak połączenia z serwerem"
    else -> e.message ?: "nieznany błąd"
  }
  private var shownAt = 0L
  private fun update(j: Job, now: Boolean = false) {
    val t = System.currentTimeMillis(); if (!now && t - shownAt < 700) return
    shownAt = t; ui.post { if (current === j) { show(); listener?.invoke(null, false) } }
  }
  private fun go(job: Job) = check(!job.halt) { "anulowano" }

  // ---- transmisja HLS ----
  /** Najpierw wszystkie części na dysk (przerwane pobieranie dobiera tylko brakujące), potem złożenie w MP4. */
  private fun stream(job: Job, box: File): Uri {
    val c = job.choice; var list = Net.playlist(c.url, c.headers); var sound = c.audio
    if (list.variants.isNotEmpty()) { // adres główny: wybierz wersję o żądanej wysokości albo najlepszą
      val v = list.variants.firstOrNull { it.height == c.height } ?: list.variants.maxBy { it.bitrate }; sound = v.audio; list = Net.playlist(v.url, c.headers)
    }
    check(list.segments.isNotEmpty()) { "transmisja jest pusta" }
    check(list.ended) { "to transmisja na żywo, która jeszcze trwa" }
    val video = Hls.main(list.segments); val lists = if (sound == null) listOf(video) else listOf(video, Hls.main(Net.playlist(sound, c.headers).segments))
    val files = java.util.IdentityHashMap<Hls.Segment, File>(); val inits = java.util.IdentityHashMap<Hls.Segment, File>()
    lists.forEachIndexed { n, l -> l.forEachIndexed { i, s -> files[s] = File(box, "$n-$i"); s.init?.let { x -> inits.getOrPut(x) { File(box, "$n-init${inits.size}") } } } }
    val stamp = lists.joinToString { l -> "${l.size}:${(l.sumOf { it.duration } * 10).toLong()}" }; val info = File(box, "info")
    if (!info.exists() || info.readText() != stamp) { box.listFiles()?.forEach { it.delete() }; info.writeText(stamp) }
    val all = inits.entries + lists.flatten().map { java.util.AbstractMap.SimpleEntry(it, files[it]!!) }
    val ready = AtomicLong(); val keys = ConcurrentHashMap<String, ByteArray>(); val pool = Executors.newFixedThreadPool(5)
    try {
      all.map { (s, f) -> pool.submit {
        if (f.exists()) job.bytes.addAndGet(f.length()) else { go(job); val t = File(box, f.name + ".tmp"); t.writeBytes(part(job, s, c.headers, keys)); if (!t.renameTo(f)) throw IOException("nie można zapisać części") }
        job.percent = (ready.incrementAndGet() * 97 / all.size).toInt(); update(job)
      } }.forEach { try { it.get() } catch (e: java.util.concurrent.ExecutionException) { throw e.cause ?: e } }
      go(job)
      return saveMedia(job.name, "mp4", "video/mp4") { out -> Remux(out, pool) { s -> go(job); (files[s] ?: inits[s]!!).let { f -> f.readBytes().also { if (s in files) f.delete() } } }.run(lists) }
    } finally { pool.shutdownNow(); pool.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS) }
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
      go(job)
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
  private fun file(job: Job, box: File): Uri {
    val c = job.choice
    fun load(url: String, name: String, from: Int, share: Int): File {
      val to = File(box, name); val info = File(box, "$name.size"); var total = runCatching { info.readText().toLong() }.getOrDefault(-1L); var fails = 0
      if (total < 0) to.delete()
      var pos = to.length(); job.bytes.addAndGet(pos)
      FileOutputStream(to, true).use { out ->
        while (total < 0 || pos < total) {
          go(job)
          try {
            val con = Net.open(url, c.headers, "bytes=$pos-${pos + 9_999_999}"); val partial = con.responseCode == 206
            check(con.contentType?.startsWith("text/html") != true) { "to strona, a nie plik z filmem" }
            val whole = if (partial) con.getHeaderField("Content-Range")?.substringAfter('/')?.toLongOrNull() ?: Long.MAX_VALUE else con.contentLengthLong.takeIf { it >= 0 } ?: Long.MAX_VALUE
            // Serwer bez wznawiania albo inny plik niż poprzednio: od początku.
            if (pos > 0 && (!partial || (total >= 0 && whole != total))) { out.channel.truncate(0); pos = 0; if (partial) { total = -1; con.disconnect(); continue } }
            total = whole; if (total < Long.MAX_VALUE) info.writeText("$total")
            val before = pos
            con.inputStream.use { input -> val b = ByteArray(65536)
              while (true) { go(job); val n = input.read(b); if (n < 0) break; out.write(b, 0, n); pos += n; job.bytes.addAndGet(n.toLong())
                if (total < Long.MAX_VALUE) job.percent = (from + pos * share / total).toInt().coerceAtMost(99); update(job) } }
            if (total == Long.MAX_VALUE && (!partial || pos == before)) return to
            if (pos == before) throw IOException("serwer przerwał pobieranie"); fails = 0
          } catch (e: IOException) { if (++fails > 4 || (e is Net.Status && e.code in listOf(401, 403, 404, 410))) throw e; Thread.sleep(500L shl fails) }
        }
      }
      return to
    }
    var done = load(c.url, "film", 0, if (c.audio == null) 100 else 90)
    if (c.audio != null) { val sound = load(c.audio, "dzwiek", 90, 9); val both = File(box, "razem"); merge(done, sound, both); done = both }
    val type = when (c.ext) { "m4a" -> "audio/mp4"; "webm" -> "video/webm"; "mkv" -> "video/x-matroska"; "mov" -> "video/quicktime"; else -> "video/mp4" }
    return saveMedia(job.name, if (c.ext in listOf("m4a", "webm", "mkv", "mov")) c.ext else "mp4", type) { out -> done.inputStream().use { it.copyTo(out) } }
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
