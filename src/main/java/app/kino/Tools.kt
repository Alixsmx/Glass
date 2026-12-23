package app.kino

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.time.LocalDate

/** Pobrane filmy: zapis zostaje tylko w prywatnym folderze aplikacji. Ze źródła zapamiętuje samą nazwę strony. */
object History {
  data class Entry(val name: String, val uri: String, val host: String, val quality: String, val size: Long, val time: Long)
  private fun file(c: Context) = File(c.filesDir, "history.json")
  @Synchronized fun list(c: Context): List<Entry> = runCatching { JSONArray(file(c).readText()).let { a -> (0 until a.length()).map { a.getJSONObject(it) }.map { Entry(it.getString("name"), it.getString("uri"), it.getString("host"), it.getString("quality"), it.getLong("size"), it.getLong("time")) } } }.getOrDefault(emptyList())
  @Synchronized fun add(c: Context, e: Entry) { val all = (listOf(e) + list(c)).take(200)
    file(c).writeText(JSONArray(all.map { JSONObject().put("name", it.name).put("uri", it.uri).put("host", it.host).put("quality", it.quality).put("size", it.size).put("time", it.time) }).toString()) }
  @Synchronized fun clear(c: Context) { file(c).delete() }
}

/** Czas oglądania. Liczy się tylko w telefonie i nigdzie nie jest wysyłany. */
object Stats {
  fun add(p: SharedPreferences, uri: String?, ms: Long) { if (ms <= 0) return
    val day = "s:${LocalDate.now()}"; p.edit().putLong(day, p.getLong(day, 0) + ms).putLong("sum", p.getLong("sum", 0) + ms).apply { if (uri != null) putLong("w:$uri", p.getLong("w:$uri", 0) + ms) }.apply() }
  fun days(p: SharedPreferences, n: Int) = (0L until n).sumOf { p.getLong("s:${LocalDate.now().minusDays(it)}", 0) }
  fun clear(p: SharedPreferences) = p.edit().apply { p.all.keys.filter { it == "sum" || it.startsWith("s:") || it.startsWith("w:") }.forEach { remove(it) } }.apply()
  fun text(ms: Long): String { val m = ms / 60000; return if (m < 60) "$m min" else "${m / 60} h ${m % 60} min" }
}

object Doubles {
  /** Grupy plików identycznych co do bajta. Czyta tylko pliki o tym samym rozmiarze. */
  fun find(c: Context, list: List<Video>, progress: (Int) -> Unit): List<List<Video>> {
    val same = list.filter { it.size > 0 }.groupBy { it.size }.values.filter { it.size > 1 }
    val likely = same.flatMap { g -> g.groupBy { hash(c, it, 1 shl 20) }.filterKeys { it != null }.values.filter { it.size > 1 } }
    val total = likely.sumOf { g -> g.sumOf { it.size } }.coerceAtLeast(1); var read = 0L
    return likely.flatMap { g -> g.groupBy { v -> hash(c, v, Long.MAX_VALUE) { n -> read += n; progress((read * 100 / total).toInt().coerceAtMost(100)) } }.filterKeys { it != null }.values.filter { it.size > 1 } }
  }
  fun empty(c: Context, list: List<Video>) = list.filter { v -> v.size == 0L && runCatching { c.contentResolver.openFileDescriptor(v.uri, "r")!!.use { it.statSize == 0L } }.getOrDefault(false) }
  private fun hash(c: Context, v: Video, most: Long, tick: (Int) -> Unit = {}): String? = runCatching {
    val d = MessageDigest.getInstance("SHA-256"); val b = ByteArray(1 shl 18); var left = most
    c.contentResolver.openInputStream(v.uri)!!.use { i -> while (left > 0) { val n = i.read(b, 0, minOf(b.size.toLong(), left).toInt()); if (n < 0) break; d.update(b, 0, n); left -= n; tick(n) } }
    d.digest().joinToString("") { "%02x".format(it) }
  }.getOrNull()
  private fun hash(c: Context, v: Video, most: Int) = hash(c, v, most.toLong())
}
