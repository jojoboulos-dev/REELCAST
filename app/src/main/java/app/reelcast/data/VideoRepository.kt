package app.reelcast.data

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

data class Video(
    val uri: Uri,
    val title: String,
    val displayName: String,
    val durationMs: Long,
    val sizeBytes: Long,
    val folderId: String,
    val folderName: String,
    /** Real file path when the system still reports it (used for sidecar subtitles). */
    val path: String?,
    val dateAdded: Long,
    val mimeType: String?,
)

data class VideoFolder(val id: String, val name: String, val path: String?, val videos: List<Video>)

object VideoRepository {
    suspend fun loadFolders(context: Context): List<VideoFolder> = withContext(Dispatchers.IO) {
        val videos = query(context)
        videos.groupBy { it.folderId }
            .map { (id, list) ->
                val first = list.first()
                VideoFolder(
                    id = id,
                    name = first.folderName,
                    path = first.path?.let { File(it).parent },
                    videos = list.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.displayName }),
                )
            }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
    }

    @Suppress("DEPRECATION")
    private fun query(context: Context): List<Video> {
        val collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.TITLE,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.BUCKET_ID,
            MediaStore.Video.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Video.Media.DATA,
            MediaStore.Video.Media.DATE_ADDED,
            MediaStore.Video.Media.MIME_TYPE,
        )
        val out = ArrayList<Video>()
        context.contentResolver.query(collection, projection, null, null, null)?.use { c ->
            val idCol = c.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
            val titleCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.TITLE)
            val nameCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
            val durCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
            val sizeCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
            val bucketCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.BUCKET_ID)
            val bucketNameCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.BUCKET_DISPLAY_NAME)
            val dataCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.DATA)
            val dateCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_ADDED)
            val mimeCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.MIME_TYPE)
            while (c.moveToNext()) {
                val id = c.getLong(idCol)
                val name = c.getString(nameCol) ?: "Video $id"
                out += Video(
                    uri = ContentUris.withAppendedId(collection, id),
                    title = c.getString(titleCol) ?: name.substringBeforeLast('.'),
                    displayName = name,
                    durationMs = c.getLong(durCol),
                    sizeBytes = c.getLong(sizeCol),
                    folderId = c.getString(bucketCol) ?: "root",
                    folderName = c.getString(bucketNameCol) ?: "Internal storage",
                    path = c.getString(dataCol),
                    dateAdded = c.getLong(dateCol),
                    mimeType = c.getString(mimeCol),
                )
            }
        }
        return out
    }
}

/** Holds the list the player can step through with next / previous. Kept in memory to avoid huge intents. */
object Playlist {
    var items: List<Video> = emptyList()
}

fun formatDuration(ms: Long): String {
    if (ms <= 0) return "0:00"
    val total = ms / 1000
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

fun formatSize(bytes: Long): String {
    if (bytes <= 0) return ""
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1024) "%.2f GB".format(mb / 1024) else "%.0f MB".format(mb)
}
