package app.reelcast

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import app.reelcast.cast.CastManager
import app.reelcast.data.Prefs
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.VideoFrameDecoder

class ReelcastApp : Application(), ImageLoaderFactory {
    lateinit var prefs: Prefs
        private set
    lateinit var cast: CastManager
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        prefs = Prefs(this)
        cast = CastManager(this, prefs)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CAST_CHANNEL, "Casting", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown while a video is playing on your TV"
            }
        )
    }

    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .components { add(VideoFrameDecoder.Factory()) }
        .crossfade(true)
        .build()

    companion object {
        const val CAST_CHANNEL = "cast"
        lateinit var instance: ReelcastApp
            private set
    }
}
