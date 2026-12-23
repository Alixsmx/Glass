package app.kino

import android.app.PendingIntent
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.util.Size
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CacheBitmapLoader
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import androidx.media3.common.Player as Base

/** Trzyma dźwięk przy zgaszonym ekranie i pokazuje sterowanie w powiadomieniu. */
@UnstableApi
class Play : MediaSessionService() {
  override fun onCreate() {
    super.onCreate(); service = this
    setMediaNotificationProvider(DefaultMediaNotificationProvider.Builder(this).build().apply { setSmallIcon(R.drawable.i_play) })
    session?.let { addSession(it) }
  }
  override fun onGetSession(info: MediaSession.ControllerInfo) = session
  override fun onTaskRemoved(i: Intent?) { session?.player?.pause(); stopSelf() }
  override fun onDestroy() { service = null; super.onDestroy() }

  companion object {
    private var session: MediaSession? = null; private var service: Play? = null
    fun attach(app: Main, player: Base, step: (Int) -> Unit) {
      val more = intArrayOf(Base.COMMAND_SEEK_TO_NEXT, Base.COMMAND_SEEK_TO_PREVIOUS, Base.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, Base.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
      val shown = object : ForwardingPlayer(player) { // kolejką zarządza aplikacja, nie ExoPlayer
        override fun getAvailableCommands() = super.getAvailableCommands().buildUpon().addAll(*more).build()
        override fun isCommandAvailable(c: Int) = c in more || super.isCommandAvailable(c)
        override fun seekToNext() = step(1)
        override fun seekToNextMediaItem() = step(1)
        override fun seekToPrevious() = if (currentPosition > 5000) seekTo(0) else step(-1)
        override fun seekToPreviousMediaItem() = step(-1)
      }
      val pool = MoreExecutors.listeningDecorator(Executors.newSingleThreadExecutor())
      val covers = object : BitmapLoader {
        override fun supportsMimeType(m: String) = false
        override fun decodeBitmap(d: ByteArray): ListenableFuture<Bitmap> = loadBitmap(Uri.EMPTY)
        override fun loadBitmap(u: Uri): ListenableFuture<Bitmap> = pool.submit(Callable { app.applicationContext.contentResolver.loadThumbnail(u, Size(512, 320), null) })
      }
      session = MediaSession.Builder(app, shown).setId("kino${System.nanoTime()}").setBitmapLoader(CacheBitmapLoader(covers))
        .setSessionActivity(PendingIntent.getActivity(app, 0, Intent(app, Main::class.java), PendingIntent.FLAG_IMMUTABLE)).build().also { service?.addSession(it) }
    }
    fun detach() { session?.let { s -> service?.removeSession(s); s.release() }; session = null }
  }
}
