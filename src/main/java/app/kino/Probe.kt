package app.kino

import android.media.MediaMetadataRetriever
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Zagląda pod każdy znaleziony adres i sprawdza, czy to naprawdę film, jak długi i w jakiej jakości. */
object Probe {
  fun films(links: Map<String, Map<String, String>>, name: String, page: String): List<Film> {
    val pool = Executors.newFixedThreadPool(6)
    val tasks = links.entries.mapIndexed { i, (url, headers) -> pool.submit(Callable { runCatching { one(i, url, headers) }.getOrNull() }) }
    val until = System.nanoTime() + 20_000_000_000
    val found = tasks.mapNotNull { runCatching { it.get(maxOf(1, until - System.nanoTime()), TimeUnit.NANOSECONDS) }.getOrNull() }
    pool.shutdownNow()
    return Hls.films(found, name, page)
  }
  private fun one(order: Int, url: String, headers: Map<String, String>): Hls.Found? {
    if ("m3u8" in url.lowercase()) return playlist(order, url, headers)
    val c = Net.open(url, headers, "bytes=0-1"); val type = c.contentType?.lowercase() ?: ""
    val size = c.getHeaderField("Content-Range")?.substringAfter('/')?.toLongOrNull() ?: c.contentLengthLong; c.disconnect()
    if ("mpegurl" in type) return playlist(order, url, headers)
    if (!type.startsWith("video/") && "octet-stream" !in type && "mp4" !in type || "mp2t" in type) return null
    if (size in 0 until 1_000_000) return null
    var duration = 0L; var height = 0
    MediaMetadataRetriever().let { m -> runCatching {
      m.setDataSource(url, headers); duration = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
      val h = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0; val w = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0; height = minOf(w, h)
    }; runCatching { m.release() } }
    val ext = url.substringBefore('?').substringAfterLast('.', "mp4").lowercase().takeIf { it in listOf("webm", "mkv", "mov") } ?: "mp4"
    return Hls.Found(order, duration, listOf(Choice(url, height, headers = headers, size = maxOf(size, 0), ext = ext)))
  }
  private fun playlist(order: Int, url: String, headers: Map<String, String>): Hls.Found? {
    val list = Net.playlist(url, headers)
    if (list.variants.isEmpty()) return if (list.segments.isEmpty()) null else Hls.Found(order, if (list.ended) list.duration else 0, listOf(Choice(url, hls = true, headers = headers)), live = !list.ended)
    val media = list.variants.sortedByDescending { it.height }.firstNotNullOfOrNull { v -> runCatching { Net.playlist(v.url, headers) }.getOrNull() } ?: return null
    return Hls.Found(order, if (media.ended) media.duration else 0, list.variants.map { Choice(it.url, it.height, it.audio, true, headers, it.bitrate) },
      Choice(url, hls = true, headers = headers), (list.variants.map { it.url } + list.renditions).toSet(), !media.ended)
  }
}
