package app.kino

import android.media.MediaCodec
import androidx.media3.common.*
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.TimestampAdjuster
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.*
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.extractor.ts.*
import androidx.media3.muxer.Mp4Muxer
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future

/** Składa części transmisji w zwykły plik MP4, od razu w trakcie pobierania i bez utraty jakości. */
@UnstableApi
class Remux(out: FileOutputStream, private val pool: ExecutorService, private val fetch: (Hls.Segment) -> ByteArray) {
  private val muxer = Mp4Muxer.Builder(out).build()
  private val tokens = HashMap<Int, Int>(); private val bases = HashMap<Int, TimestampAdjuster>()

  /** lists: sam film albo osobno obraz i dźwięk. */
  fun run(lists: List<List<Hls.Segment>>) {
    try {
      val streams = lists.mapIndexed { i, l -> Stream(l, if (lists.size == 1) 0 else if (i == 0) C.TRACK_TYPE_VIDEO else C.TRACK_TYPE_AUDIO) }
      while (true) (streams.filter { !it.over }.minByOrNull { it.time } ?: break).step()
      check(C.TRACK_TYPE_VIDEO in tokens || C.TRACK_TYPE_AUDIO in tokens) { "transmisja nie zawiera filmu" }
    } catch (e: Throwable) { runCatching { muxer.close() }; throw e }
    muxer.close()
  }

  /** Kolejne części: kilka pobiera się naprzód, ale oddawane są po kolei. */
  private inner class Stream(private val list: List<Hls.Segment>, private val only: Int) : DataReader {
    private val ahead = ArrayDeque<Future<ByteArray>>(); private var asked = 0; private var given = 0; private var group = -1
    private var bytes = ByteArray(0); private var at = 0; private var lastInit: Hls.Segment? = null
    private var extractor: Extractor? = null; private var input: ExtractorInput? = null; private val seek = PositionHolder()
    private val taken = HashSet<Int>(); var time = 0L; var over = false

    /** Wczytuje następną część tej samej grupy; false na jej końcu. */
    private fun next(): Boolean {
      val s = list.getOrNull(given) ?: return false
      if (s.group != group) return false
      while (ahead.size < 6 && asked < list.size) { val x = list[asked++]; ahead += pool.submit(Callable { fetch(x) }) }
      var part = try { ahead.removeFirst().get() } catch (e: java.util.concurrent.ExecutionException) { throw e.cause ?: e }
      if (s.init != null && s.init !== lastInit) { part = fetch(s.init) + part; lastInit = s.init }
      bytes = part; at = 0; given++
      return true
    }
    override fun read(to: ByteArray, offset: Int, length: Int): Int {
      if (length == 0) return 0
      while (at >= bytes.size) if (!next()) return C.RESULT_END_OF_INPUT
      val n = minOf(length, bytes.size - at); bytes.copyInto(to, offset, at, at + n); at += n; return n
    }
    private fun open(): Boolean {
      val s = list.getOrNull(given) ?: return false
      group = s.group; lastInit = null; taken.clear()
      val start = (list.take(given).sumOf { it.duration } * 1_000_000).toLong()
      while (at >= bytes.size) if (!next()) return open()
      // Obraz i dźwięk tej samej grupy dostają wspólny początek, więc zostają zsynchronizowane.
      val clock = bases.getOrPut(group) { TimestampAdjuster(start) }
      val e: Extractor = when {
        bytes[0] == 0x47.toByte() -> TsExtractor(TsExtractor.MODE_HLS, TsExtractor.FLAG_EMIT_RAW_SUBTITLE_DATA, SubtitleParser.Factory.UNSUPPORTED, clock, DefaultTsPayloadReaderFactory(DefaultTsPayloadReaderFactory.FLAG_IGNORE_SPLICE_INFO_STREAM), TsExtractor.DEFAULT_TIMESTAMP_SEARCH_BYTES)
        bytes.size > 8 && String(bytes, 4, 4, Charsets.ISO_8859_1) in setOf("ftyp", "styp", "moov", "moof", "sidx", "emsg", "free") -> FragmentedMp4Extractor(FragmentedMp4Extractor.FLAG_EMIT_RAW_SUBTITLE_DATA, clock)
        bytes[0] == 0xFF.toByte() || String(bytes, 0, minOf(3, bytes.size), Charsets.ISO_8859_1) == "ID3" -> AdtsExtractor()
        else -> error("nieznany format transmisji")
      }
      val shift = if (e is AdtsExtractor) start else 0L
      e.init(object : ExtractorOutput {
        override fun track(id: Int, type: Int): TrackOutput = Track(type, shift)
        override fun endTracks() {}
        override fun seekMap(map: SeekMap) {}
      })
      extractor = e; input = DefaultExtractorInput(this, 0, C.LENGTH_UNSET.toLong()); return true
    }
    fun step() {
      val e = extractor ?: return run { if (!open()) over = true }
      if (Thread.interrupted()) throw InterruptedException()
      when (e.read(input!!, seek)) {
        Extractor.RESULT_END_OF_INPUT -> { e.release(); extractor = null }
        // Transmisja jest czytana po kolei; skok oznaczałby inny rodzaj pliku.
        Extractor.RESULT_SEEK -> check(seek.position >= input!!.position) { "nieobsługiwany układ pliku" }.also { input!!.skipFully((seek.position - input!!.position).toInt()) }
      }
    }

    private inner class Track(private val type: Int, private val shift: Long) : TrackOutput {
      private var data = ByteArray(1 shl 18); private var size = 0; private var token: Int? = null
      private val wanted = if (only != 0) type == only else type == C.TRACK_TYPE_VIDEO || type == C.TRACK_TYPE_AUDIO; private var last = -1L
      private fun room(n: Int) { if (size + n > data.size) data = data.copyOf(maxOf(data.size * 2, size + n)) }
      override fun format(f: Format) {
        // Pierwsza ścieżka obrazu i pierwsza dźwięku; kolejne grupy piszą dalej do tych samych.
        if (!wanted || token != null) return
        if (type in taken) return
        if (f.drmInitData != null) throw Hls.Protected()
        token = tokens.getOrPut(type) {
          if (type == C.TRACK_TYPE_AUDIO) check(f.sampleMimeType == MimeTypes.AUDIO_AAC || f.sampleMimeType == MimeTypes.AUDIO_OPUS) { "nieobsługiwany dźwięk ${f.sampleMimeType}" }
          muxer.addTrack(f)
        }
        taken += type
      }
      override fun sampleData(from: DataReader, n: Int, end: Boolean, part: Int): Int {
        room(n); val r = from.read(data, size, n)
        if (r == C.RESULT_END_OF_INPUT) { if (end) return r; throw java.io.EOFException() }
        size += r; return r
      }
      override fun sampleData(from: ParsableByteArray, n: Int, part: Int) { room(n); from.readBytes(data, size, n); size += n }
      override fun sampleMetadata(us: Long, flags: Int, length: Int, offset: Int, crypto: TrackOutput.CryptoData?) {
        if (crypto != null) throw Hls.Protected()
        val from = size - offset - length; var t = us + shift
        if (token != null && from >= 0 && length > 0 && t >= 0) {
          if (type == C.TRACK_TYPE_AUDIO) { t = maxOf(t, last + 1); last = t }
          time = maxOf(time, t)
          val info = MediaCodec.BufferInfo().apply { set(0, length, t, if (flags and C.BUFFER_FLAG_KEY_FRAME != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0) }
          muxer.writeSampleData(token!!, ByteBuffer.wrap(data.copyOfRange(from, from + length)), info)
        }
        data.copyInto(data, 0, size - offset, size); size = offset
      }
    }
  }
}
