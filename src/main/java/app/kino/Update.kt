package app.kino

import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** Nowa wersja z GitHub Releases: numer, opis zmian i plik APK. */
data class Update(val version: String, val notes: String, val size: Long, val url: String, val sha: String) {
  /** Pobiera APK i sprawdza jego sumę kontrolną; gotowego pliku nie pobiera drugi raz. */
  fun load(dir: File, progress: (Int) -> Unit): File {
    val file = File(dir, "FH-$version.apk"); if (file.length() == size && sha == hash(file)) return file
    dir.deleteRecursively(); dir.mkdirs(); val temp = File(dir, "temp")
    open(url).inputStream.use { input -> temp.outputStream().use { out ->
      val b = ByteArray(65536); var done = 0L
      while (true) { val n = input.read(b); if (n < 0) break; out.write(b, 0, n); done += n; progress((done * 100 / size).toInt().coerceAtMost(100)) }
    } }
    if (temp.length() != size || sha != hash(temp)) { temp.delete(); throw IOException("plik jest uszkodzony, spróbuj ponownie") }
    check(temp.renameTo(file)) { "nie można zapisać pliku" }; return file
  }
  companion object {
    fun check(): Update? = open("https://api.github.com/repos/${BuildConfig.REPO}/releases/latest").inputStream.bufferedReader().use { parse(it.readText(), BuildConfig.REPO, BuildConfig.VERSION_NAME) }
    /** null, gdy wydanie nie jest nowsze albo nie ma w nim kompletnego APK. */
    fun parse(text: String, repo: String, current: String): Update? {
      val r = JSONObject(text); val version = Regex("v(\\d+(?:\\.\\d+)+)").matchEntire(r.getString("tag_name"))?.groupValues?.get(1) ?: return null
      if (!newer(version, current)) return null
      val list = r.getJSONArray("assets"); val a = (0 until list.length()).map { list.getJSONObject(it) }.firstOrNull { it.getString("name").endsWith(".apk") } ?: return null
      val url = a.getString("browser_download_url"); val sha = a.optString("digest").removePrefix("sha256:")
      if (!url.startsWith("https://github.com/$repo/", true) || sha.length != 64 || a.getLong("size") <= 0) return null
      val notes = r.optString("body").lines().map { it.trim().replace("**", "").replace(Regex("^#+ *"), "").replace(Regex("^[-*] +"), "•  ") }.joinToString("\n").trim()
      return Update(version, notes.ifEmpty { "Poprawki i ulepszenia" }, a.getLong("size"), url, sha)
    }
    fun newer(a: String, b: String): Boolean {
      val x = a.split('.').map { it.toIntOrNull() ?: 0 }; val y = b.split('.').map { it.toIntOrNull() ?: 0 }
      return (0 until maxOf(x.size, y.size)).map { (x.getOrElse(it) { 0 }).compareTo(y.getOrElse(it) { 0 }) }.firstOrNull { it != 0 }.let { it != null && it > 0 }
    }
    private fun open(url: String) = (URL(url).openConnection() as HttpURLConnection).apply { connectTimeout = 15000; readTimeout = 25000; setRequestProperty("User-Agent", "FH-odtwarzacz") }
    private fun hash(f: File) = MessageDigest.getInstance("SHA-256").let { d -> f.inputStream().use { i -> val b = ByteArray(65536); while (true) { val n = i.read(b); if (n < 0) break; d.update(b, 0, n) } }; d.digest().joinToString("") { "%02x".format(it) } }
  }
}
