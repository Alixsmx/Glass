package app.kino

import java.net.URL

/** Jedna wersja filmu: plik albo transmisja HLS w danej jakości. */
data class Choice(val url: String, val height: Int = 0, val audio: String? = null, val hls: Boolean = false, val headers: Map<String, String> = emptyMap(),
                  val bitrate: Long = 0, val size: Long = 0, val ext: String = "mp4") {
  val label get() = if (ext == "m4a") "Sam dźwięk" else if (height > 0) "${height}p" else "Oryginalna jakość"
}
/** Film ze strony: wszystkie znalezione linki do tego samego filmu są tu połączone. Czas w ms. */
data class Film(val name: String, val page: String, val duration: Long, val options: List<Choice>, val stream: Choice? = null, val live: Boolean = false,
                val subs: Map<String, String> = emptyMap()) {
  val best get() = stream ?: options.filter { it.ext != "m4a" }.let { l -> l.firstOrNull { it.height in 1..1080 } ?: l.firstOrNull() }
  /** Niska rozdzielczość albo obraz mocno ściśnięty. */
  fun weak(c: Choice): Boolean { val rate = if (c.bitrate > 0) c.bitrate else if (c.size > 0 && duration > 0) c.size * 8000 / duration else 0
    return c.ext != "m4a" && (c.height in 1..479 || (c.height >= 480 && rate > 0 && rate < c.height.toLong() * c.height * 6 / 5)) }
  /** Szacowany rozmiar w bajtach albo 0. */
  fun size(c: Choice) = if (c.size > 0) c.size else c.bitrate / 8 * duration / 1000
}

/** Parser list m3u8. Bez zależności od Androida, żeby dało się go testować. */
object Hls {
  class Range(val from: Long, val length: Long)
  class Key(val url: String, val iv: ByteArray?)
  class Segment(val url: String, val duration: Double, val range: Range?, val key: Key?, val number: Long, val init: Segment?, val group: Int)
  class Variant(val url: String, val height: Int, val bitrate: Long, val audio: String?)
  class Playlist(val variants: List<Variant>, val renditions: List<String>, val segments: List<Segment>, val ended: Boolean) {
    val duration get() = (segments.sumOf { it.duration } * 1000).toLong()
  }
  class Protected : Exception("ten film jest zabezpieczony (DRM)")

  private val ATTRIBUTE = Regex("([A-Z0-9-]+)=(\"[^\"]*\"|[^,]*)")
  private fun attributes(s: String) = ATTRIBUTE.findAll(s).associate { it.groupValues[1] to it.groupValues[2].trim('"') }
  private fun hex(s: String) = s.removePrefix("0x").removePrefix("0X").padStart(32, '0').chunked(2).map { it.toInt(16).toByte() }.toByteArray()

  fun parse(text: String, base: String): Playlist {
    require(text.trimStart('\uFEFF', ' ', '\n', '\r').startsWith("#EXTM3U")) { "to nie jest lista HLS" }
    fun full(u: String) = URL(URL(base), u).toString()
    val variants = ArrayList<Variant>(); val segments = ArrayList<Segment>(); val audio = LinkedHashMap<String, String>(); val renditions = ArrayList<String>()
    val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
    lines.filter { it.startsWith("#EXT-X-MEDIA:") }.forEach { l -> val a = attributes(l.substringAfter(':')); val uri = a["URI"] ?: return@forEach
      renditions += full(uri)
      if (a["TYPE"] == "AUDIO") { val g = a["GROUP-ID"] ?: ""; if (g !in audio || a["DEFAULT"] == "YES") audio[g] = full(uri) } }
    var stream: Map<String, String>? = null; var duration = 0.0; var range: Range? = null; var key: Key? = null; var init: Segment? = null
    var number = 0L; var group = 0; var ended = false; var next = 0L; var locked = false
    fun range(s: String, start: Long): Range { val n = s.substringBefore('@').trim().toLong(); return Range(if ('@' in s) s.substringAfter('@').trim().toLong() else start, n) }
    for (l in lines) when {
      l.startsWith("#EXT-X-STREAM-INF:") -> stream = attributes(l.substringAfter(':'))
      l.startsWith("#EXTINF:") -> duration = l.substringAfter(':').substringBefore(',').trim().toDoubleOrNull() ?: 0.0
      l.startsWith("#EXT-X-BYTERANGE:") -> range = range(l.substringAfter(':'), next)
      l.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> number = l.substringAfter(':').trim().toLongOrNull() ?: 0
      l == "#EXT-X-DISCONTINUITY" -> if (segments.isNotEmpty()) group++
      l == "#EXT-X-ENDLIST" -> ended = true
      l.startsWith("#EXT-X-PLAYLIST-TYPE:VOD") -> ended = true
      l.startsWith("#EXT-X-KEY:") -> { val a = attributes(l.substringAfter(':')); val format = a["KEYFORMAT"] ?: "identity"
        when (a["METHOD"]) { "NONE" -> { key = null; locked = false }
          "AES-128" -> if (format == "identity") { key = Key(full(a["URI"] ?: throw Protected()), a["IV"]?.let(::hex)); locked = false } else if (key == null) locked = true
          else -> locked = true } }
      l.startsWith("#EXT-X-MAP:") -> { val a = attributes(l.substringAfter(':')); init = Segment(full(a["URI"]!!), 0.0, a["BYTERANGE"]?.let { range(it, 0) }, key, number, null, group) }
      l[0] == '#' -> {}
      stream != null -> { val a = stream!!; stream = null
        // Wersje z samym dźwiękiem nie mają rozdzielczości, a mają listę kodeków bez obrazu.
        val codecs = a["CODECS"] ?: ""; if (a["RESOLUTION"] != null || codecs.isEmpty() || Regex("avc|hvc|hev|vp0?9|av01|dvh").containsMatchIn(codecs))
          variants += Variant(full(l), a["RESOLUTION"]?.substringAfter('x')?.toIntOrNull() ?: 0, (a["AVERAGE-BANDWIDTH"] ?: a["BANDWIDTH"])?.toLongOrNull() ?: 0, a["AUDIO"]?.let { audio[it] }) }
      else -> { if (locked) throw Protected()
        segments += Segment(full(l), duration, range, key, number++, init, group); next = range?.let { it.from + it.length } ?: 0; range = null; duration = 0.0 }
    }
    return Playlist(variants, renditions, segments, ended)
  }

  /** Wycina wstawki z innego źródła (np. reklamy), jeśli stanowią małą część filmu. */
  fun main(list: List<Segment>): List<Segment> {
    if (list.isEmpty() || list.last().group == list.first().group) return list
    val source = list.groupBy { it.group }.mapValues { (_, s) -> s[0].url.substringBefore('?').substringBeforeLast('/') }
    val time = list.groupBy { source[it.group]!! }.mapValues { (_, s) -> s.sumOf { it.duration } }
    val top = time.maxByOrNull { it.value }!!
    return if (top.value > time.values.sum() * 0.9) list.filter { source[it.group] == top.key } else list
  }

  /** Wynik sprawdzenia jednego adresu. */
  class Found(val order: Int, val duration: Long, val options: List<Choice>, val stream: Choice? = null, val children: Set<String> = emptySet(), val live: Boolean = false)
  private fun plain(url: String) = url.substringBefore('?')

  /** Łączy adresy tego samego filmu (ten sam czas trwania) i odrzuca zwiastuny, podglądy i reklamy. */
  fun films(all: List<Found>, name: String, page: String): List<Film> {
    val children = all.flatMapTo(HashSet()) { f -> f.children.map(::plain) }
    val real = all.filter { f -> f.children.isNotEmpty() || f.options.none { plain(it.url) in children } }
    val known = real.filter { it.duration > 0 }
    if (known.isEmpty()) {
      // Czasu nie da się poznać: zostaje największy plik albo transmisja na żywo.
      val one = real.maxWithOrNull(compareBy<Found> { it.live }.thenBy { f -> f.options.maxOfOrNull { it.size } ?: 0 }.thenBy { it.order }) ?: return emptyList()
      return listOf(Film(name, page, 0, one.options, one.stream, one.live))
    }
    val longest = known.maxOf { it.duration }; val groups = ArrayList<MutableList<Found>>()
    known.filter { it.duration >= longest / 4 }.sortedByDescending { it.duration }.forEach { f ->
      val near = groups.firstOrNull { kotlin.math.abs(it[0].duration - f.duration) <= maxOf(3000L, it[0].duration / 200) }
      if (near != null) near += f else groups += mutableListOf(f)
    }
    return groups.sortedByDescending { g -> g.maxOf { it.order } }.mapIndexed { i, g ->
      val newest = g.sortedWith(compareByDescending<Found> { it.stream != null }.thenByDescending { it.order })
      val options = newest.flatMap { it.options }.let { o -> o.filter { it.height > 0 }.ifEmpty { o.take(1) } }.sortedWith(compareByDescending<Choice> { it.height }.thenByDescending { it.bitrate }).distinctBy { it.height }
      Film(if (groups.size == 1) name else "$name (${i + 1})", page, g[0].duration, options, newest.firstNotNullOfOrNull { it.stream }, g.all { it.live })
    }
  }
}
