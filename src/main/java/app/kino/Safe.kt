package app.kino

import android.content.Context
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.media3.common.util.UnstableApi
import java.io.File
import java.io.FileInputStream
import java.io.IOException

/** Czy film leży w folderze prywatnym. */
val Video.hidden get() = uri.scheme == "file"

/** Folder prywatny: pliki leżą w pamięci aplikacji, więc nie widzi ich galeria ani inne aplikacje. Nazwa pliku to „czas~nazwa”. */
@UnstableApi
object Safe {
  @Volatile private var busy = false
  private fun dir(c: Context) = File(c.filesDir, "private").apply { mkdirs() }
  /** Resztki przerwanego kopiowania. */
  fun clean(c: Context) { if (!busy) dir(c).listFiles().orEmpty().filter { it.name.endsWith(".part") }.forEach { it.delete() } }
  fun list(c: Context): List<Video> = dir(c).listFiles().orEmpty().filter { f -> !f.name.endsWith(".part") }.sortedByDescending { it.lastModified() }.map { f ->
    val name = f.name.substringAfter('~'); Video(Uri.fromFile(f), name, f.length(), f.name.substringBefore('~').toLongOrNull() ?: 0, if (name.endsWith(".gif", true)) GIF else MP4) }
  /** Kopiuje plik i sprawdza, czy trafił cały. Oryginał usuwa dopiero wywołujący. */
  fun add(c: Context, v: Video, tick: (Long) -> Unit): File {
    val ext = v.name.substringAfterLast('.', "mp4").take(5); val base = v.name.substringBeforeLast('.').replace('/', ' ').take(70); var n = 1
    var to: File; do { to = File(dir(c), "${v.duration}~$base${if (n > 1) " ($n)" else ""}.$ext"); n++ } while (to.exists())
    val part = File(to.path + ".part"); busy = true
    try {
      c.contentResolver.openFileDescriptor(v.uri, "r")!!.use { fd ->
        FileInputStream(fd.fileDescriptor).use { from -> part.outputStream().use { out -> val b = ByteArray(1 shl 18); while (true) { val k = from.read(b); if (k < 0) break; out.write(b, 0, k); tick(k.toLong()) }; out.fd.sync() } }
        if (part.length() == 0L || (fd.statSize > 0 && fd.statSize != part.length())) throw IOException("kopia jest niepełna")
      }
      if (!part.renameTo(to)) throw IOException("brak miejsca"); return to
    } finally { part.delete(); busy = false }
  }
  /** Oddaje plik do galerii i dopiero potem usuwa kopię prywatną. */
  fun restore(c: Context, v: Video) {
    val f = File(v.uri.path!!); val ext = v.name.substringAfterLast('.', "mp4").lowercase(); val gif = v.kind == GIF
    val type = if (gif) "image/gif" else MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)?.takeIf { it.startsWith("video/") } ?: "video/mp4"
    c.saveMedia(v.name.substringBeforeLast('.'), ext, type) { out -> f.inputStream().use { if (it.copyTo(out, 1 shl 18) != f.length()) throw IOException("kopia jest niepełna") } }
    f.delete()
  }
}
