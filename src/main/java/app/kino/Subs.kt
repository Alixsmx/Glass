package app.kino

import android.content.Context
import androidx.media3.common.Format
import androidx.media3.common.text.Cue
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.security.MessageDigest

/** Napisy z pliku, z YouTube i ze stron. Ścieżki zapisane w samym filmie obsługuje ExoPlayer. */
@UnstableApi
object Subs {
  val LANGS = listOf("pl", "en", "ru", "de", "es")
  val NAMES = listOf("Wyłączone", "Polskie", "Angielskie", "Rosyjskie", "Niemieckie", "Hiszpańskie")
  fun name(lang: String) = NAMES[LANGS.indexOf(lang) + 1].lowercase()
  fun read(i: java.io.InputStream): ByteArray { val out = java.io.ByteArrayOutputStream(); val part = ByteArray(16384); while (out.size() < 5_000_000) { val n = i.read(part); if (n < 0) break; out.write(part, 0, n) }; return out.toByteArray() }
  private val WORDS = mapOf("pl" to "się nie jest że co jak to tak na", "en" to "the you is and what are it of this", "de" to "ich nicht das und ist sie du der wir", "es" to "que no los una por el qué está para")
    .mapValues { it.value.split(' ').toSet() }

  /** Rozpoznaje język po literach i najczęstszych słowach. */
  fun guess(text: String): String? {
    val s = text.take(60_000).lowercase(); val letters = s.count { it.isLetter() }
    if (letters == 0) return null
    if (s.count { it in 'а'..'я' } > letters / 3) return "ru"
    val words = Regex("\\p{L}+").findAll(s).map { it.value }.toList()
    return WORDS.mapValues { (_, w) -> words.count { it in w } }.maxByOrNull { it.value }?.takeIf { it.value > 0 }?.key
  }
  /** Stare pliki .srt często nie są w UTF-8, więc kodowanie trzeba odgadnąć. */
  fun text(b: ByteArray): String {
    fun read(name: String) = String(b, Charset.forName(name)).removePrefix("\uFEFF")
    if (b.size > 1 && (b[0].toInt() and 255 to (b[1].toInt() and 255)).let { it == 0xFF to 0xFE || it == 0xFE to 0xFF }) return read("UTF-16")
    runCatching { return Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(b)).toString().removePrefix("\uFEFF") }
    if (b.count { it < 0 } > b.count { it in 65..90 || it in 97..122 }) return read("windows-1251")
    return read("windows-1250").let { if (guess(it) in listOf("de", "es")) read("windows-1252") else it }
  }
  fun parse(text: String): List<CuesWithTiming> {
    val head = text.trimStart().take(2000)
    val type = if (head.startsWith("WEBVTT")) "text/vtt" else if ("[Script Info]" in head) "text/x-ssa" else if ("<tt" in head) "application/ttml+xml" else "application/x-subrip"
    val out = ArrayList<CuesWithTiming>()
    runCatching { DefaultSubtitleParserFactory().create(Format.Builder().setSampleMimeType(type).build()).parse(text.toByteArray(), SubtitleParser.OutputOptions.allCues()) { if (it.cues.isNotEmpty() && it.durationUs > 0) out += it } }
    return out
  }
  fun at(list: List<CuesWithTiming>, us: Long): List<Cue> = list.filter { us >= it.startTimeUs && us < it.startTimeUs + it.durationUs }.flatMap { it.cues }

  // ---- napisy dodane do filmu przez użytkownika ----
  private fun file(c: Context, key: String, lang: String) = File(c.filesDir, "subs/" + MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).take(12).joinToString("") { "%02x".format(it) } + ".$lang")
  fun save(c: Context, key: String, lang: String, text: String) = file(c, key, lang).run { parentFile!!.mkdirs(); writeText(text) }
  fun has(c: Context, key: String, lang: String) = file(c, key, lang).exists()
  fun saved(c: Context, key: String, lang: String): String? = file(c, key, lang).takeIf { it.exists() }?.readText()
  fun drop(c: Context, key: String) = LANGS.forEach { file(c, key, it).delete() }

  /** Szuka napisów w sieci. Klucz to język albo „?”, gdy strona go nie podaje. */
  fun fetch(f: Film, lang: String): String? {
    val headers = (f.best?.headers ?: emptyMap())
    fun get(url: String) = runCatching { Net.open(url, headers).inputStream.use { text(read(it)) } }.getOrNull()?.takeIf { parse(it).isNotEmpty() }
    f.subs[lang]?.let { url -> get(url)?.let { return it } }
    return f.subs.filterKeys { it.startsWith("?") }.values.firstNotNullOfOrNull { url -> get(url)?.takeIf { guess(it) == lang } }
  }
}
