package app.kino

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.MediaFormatUtil
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.MediaExtractorCompat
import androidx.media3.muxer.Mp4Muxer
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer

@UnstableApi
object Clip {
  /** Wycina fragment bez utraty jakości; zaczyna od najbliższej wcześniejszej klatki kluczowej. Czas w ms. */
  fun cut(context: Context, uri: Uri, from: Long, to: Long, out: FileOutputStream, progress: (Int) -> Unit) {
    val x = MediaExtractorCompat(context); x.setDataSource(context, uri, null)
    try {
      val muxer = Mp4Muxer.Builder(out).build(); val tracks = HashMap<Int, Int>(); val types = HashSet<String>(); var main = -1
      try {
        for (i in 0 until x.trackCount) {
          val f = MediaFormatUtil.createFormatFromMediaFormat(x.getTrackFormat(i)); val mime = f.sampleMimeType ?: continue; val type = mime.substringBefore('/')
          if (type !in listOf("video", "audio") || !types.add(type)) continue
          check(type == "video" || mime == MimeTypes.AUDIO_AAC || mime == MimeTypes.AUDIO_OPUS) { "nieobsługiwany dźwięk w tym pliku" }
          tracks[i] = muxer.addTrack(f); x.selectTrack(i); if (type == "video") main = i
        }
        check(main >= 0) { "plik nie ma obrazu" }
        x.seekTo(from * 1000, MediaExtractorCompat.SEEK_TO_PREVIOUS_SYNC)
        var base = -1L; val over = HashSet<Int>(); var room = ByteBuffer.allocate(1 shl 20); val end = to * 1000
        while (over.size < tracks.size) {
          val track = x.sampleTrackIndex; if (track < 0) break
          val time = x.sampleTime; val key = x.sampleFlags and 1 != 0
          if (base < 0) { if (track == main && key) base = time else { x.advance(); continue } }
          if (time > end) { over += track; x.advance(); continue }
          if (track !in over && time >= base) {
            if (x.sampleSize > room.capacity()) room = ByteBuffer.allocate(x.sampleSize.toInt() * 2)
            room.clear(); val n = x.readSampleData(room, 0); val data = ByteArray(n).also { room.position(0); room.get(it) }
            muxer.writeSampleData(tracks[track]!!, ByteBuffer.wrap(data), MediaCodec.BufferInfo().apply { set(0, n, time - base, if (key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0) })
            if (track == main) progress(((time - base) * 100 / (end - base).coerceAtLeast(1)).toInt().coerceIn(0, 100))
          }
          x.advance()
        }
        check(base >= 0) { "nie znaleziono obrazu w tym miejscu" }
      } catch (e: Throwable) { runCatching { muxer.close() }; throw e }
      muxer.close()
    } finally { x.release() }
  }

  /** Robi płynny GIF do 10 MB; gdy wychodzi większy, próbuje mniejszych wymiarów. */
  fun gif(context: Context, uri: Uri, from: Long, to: Long, progress: (Int) -> Unit): File {
    val file = File(context.cacheDir, "fragment.gif"); val m = MediaMetadataRetriever()
    try {
      m.setDataSource(context, uri); val count = ((to - from) / 80).toInt().coerceAtLeast(2); var side = 480
      while (true) {
        val fits = file.outputStream().buffered().use { out ->
          var gif: GifWriter? = null; var i = 0
          while (i < count) {
            val b = m.getScaledFrameAtTime((from + i * 80L) * 1000, MediaMetadataRetriever.OPTION_CLOSEST, side, side)
            if (b != null) { val s = b.copy(Bitmap.Config.ARGB_8888, false); val px = IntArray(s.width * s.height); s.getPixels(px, 0, s.width, 0, 0, s.width, s.height)
              (gif ?: GifWriter(out, s.width, s.height).also { gif = it }).add(px, 8) }
            progress(++i * 100 / count); if ((gif?.size ?: 0) > LIMIT) break
          }
          checkNotNull(gif) { "nie można odczytać klatek" }.finish(); i == count && gif!!.size <= LIMIT
        }
        if (fits) return file
        side = side * 7 / 10; check(side > 100) { "fragment jest za długi na GIF do 10 MB" }
      }
    } catch (e: Throwable) { file.delete(); throw e } finally { m.release() }
  }
  private const val LIMIT = 10_000_000L
}

/** Zapis GIF: własna paleta każdej klatki, a niezmienione punkty są przezroczyste, więc plik jest mały. */
class GifWriter(private val out: OutputStream, private val w: Int, private val h: Int) {
  var size = 0L; private set
  private var shown: IntArray? = null
  private fun put(vararg b: Int) { b.forEach { out.write(it) }; size += b.size }
  private fun short(v: Int) = put(v and 255, v shr 8)
  init { "GIF89a".forEach { put(it.code) }; short(w); short(h); put(0x70, 0, 0); put(0x21, 0xFF, 11); "NETSCAPE2.0".forEach { put(it.code) }; put(3, 1, 0, 0, 0) }

  /** delay w setnych sekundy. */
  fun add(px: IntArray, delay: Int) {
    val old = shown; val changed = BooleanArray(px.size); val count = IntArray(32768); val r = LongArray(32768); val g = LongArray(32768); val b = LongArray(32768)
    for (i in px.indices) {
      val c = px[i]; val cr = c shr 16 and 255; val cg = c shr 8 and 255; val cb = c and 255
      if (old != null) { val o = old[i]; if (Math.abs(cr - (o shr 16 and 255)) + Math.abs(cg - (o shr 8 and 255)) + Math.abs(cb - (o and 255)) < 14) continue }
      changed[i] = true; val k = (cr shr 3 shl 10) or (cg shr 3 shl 5) or (cb shr 3); count[k]++; r[k] += cr.toLong(); g[k] += cg.toLong(); b[k] += cb.toLong()
    }
    val lut = IntArray(32768); val palette = palette(count, r, g, b, lut); val index = ByteArray(px.size); val now = old ?: IntArray(px.size)
    for (i in px.indices) if (changed[i]) { val c = px[i]; val d = BAYER[(i / w and 3) * 4 + (i % w and 3)]
      fun lift(v: Int) = (v + d).coerceIn(0, 255) shr 3
      var k = (lift(c shr 16 and 255) shl 10) or (lift(c shr 8 and 255) shl 5) or lift(c and 255); if (count[k] == 0) k = (c shr 19 and 31 shl 10) or (c shr 11 and 31 shl 5) or (c shr 3 and 31)
      index[i] = lut[k].toByte(); now[i] = palette[lut[k]] } else index[i] = 255.toByte()
    shown = now
    put(0x21, 0xF9, 4, 0x05); short(delay); put(255, 0)
    put(0x2C); short(0); short(0); short(w); short(h); put(0x87); for (i in 0..255) { val c = palette.getOrElse(i) { 0 }; put(c shr 16 and 255, c shr 8 and 255, c and 255) }
    lzw(index)
  }
  fun finish() { put(0x3B); out.flush() }

  /** Median cut do 255 kolorów. */
  private fun palette(count: IntArray, r: LongArray, g: LongArray, b: LongArray, lut: IntArray): IntArray {
    val all = (0 until 32768).filter { count[it] > 0 }.toIntArray(); if (all.isEmpty()) return IntArray(1)
    class Box(val c: IntArray) { val n = c.sumOf { count[it].toLong() }; val shift: Int; val span: Int
      init { var s = 0; var best = -1; for (k in intArrayOf(10, 5, 0)) { var lo = 31; var hi = 0; for (x in c) { val v = x shr k and 31; if (v < lo) lo = v; if (v > hi) hi = v }; if (hi - lo > best) { best = hi - lo; s = k } }; shift = s; span = best } }
    val boxes = java.util.PriorityQueue<Box>(256) { a, z -> java.lang.Double.compare(z.span * Math.sqrt(z.n.toDouble()), a.span * Math.sqrt(a.n.toDouble())) }; boxes += Box(all)
    while (boxes.size < 255 && boxes.peek()!!.span > 0) { val x = boxes.poll()!!; val s = x.c.sortedBy { it shr x.shift and 31 }; var sum = 0L; var cut = 0
      while (cut < s.size - 1 && sum + count[s[cut]] <= x.n / 2) sum += count[s[cut++]]
      cut = cut.coerceIn(1, s.size - 1); boxes += Box(s.subList(0, cut).toIntArray()); boxes += Box(s.subList(cut, s.size).toIntArray()) }
    return boxes.mapIndexed { i, x -> x.c.forEach { lut[it] = i }; ((x.c.sumOf { r[it] } / x.n).toInt() shl 16) or ((x.c.sumOf { g[it] } / x.n).toInt() shl 8) or (x.c.sumOf { b[it] } / x.n).toInt() }.toIntArray()
  }
  private fun lzw(px: ByteArray) {
    put(8); val block = ByteArray(255); var fill = 0; var acc = 0; var bits = 0; var width = 9; var next = 258
    fun flush() { if (fill > 0) { put(fill); out.write(block, 0, fill); size += fill; fill = 0 } }
    fun code(c: Int) { acc = acc or (c shl bits); bits += width; while (bits >= 8) { block[fill++] = acc.toByte(); if (fill == 255) flush(); acc = acc ushr 8; bits -= 8 } }
    val tree = ShortArray(4096 * 256); code(256); var at = px[0].toInt() and 255
    for (i in 1 until px.size) { val c = px[i].toInt() and 255; val k = at * 256 + c; val to = tree[k].toInt()
      if (to != 0) { at = to; continue }
      code(at); if (next < 4096) { tree[k] = next.toShort(); if (next == 1 shl width && width < 12) width++; next++ } else { code(256); tree.fill(0); width = 9; next = 258 }
      at = c }
    code(at); code(257); if (bits > 0) { block[fill++] = acc.toByte() }; flush(); put(0)
  }
  private companion object { val BAYER = intArrayOf(-4, 0, -3, 1, 2, -2, 3, -1, -3, 1, -4, 0, 3, -1, 2, -2) }
}
