package ai.silksocial.app.data.repo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Base64
import androidx.exifinterface.media.ExifInterface
import coil.annotation.ExperimentalCoilApi
import coil.imageLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI
import java.util.UUID

/** Bounded in-memory mapping from scraped image URLs to their source page URLs for hotlink Referer headers. */
object ImageRefererRegistry {
    private val map = LinkedHashMap<String, String>(64, 0.75f, true)

    @Synchronized
    fun register(imageUrl: String, pageUrl: String) {
        if (!imageUrl.startsWith("http", true) || !pageUrl.startsWith("http", true)) return
        map[imageUrl] = pageUrl
        while (map.size > 500) {
            val oldest = map.keys.firstOrNull() ?: break
            map.remove(oldest)
        }
    }

    @Synchronized
    fun refererFor(imageUrl: String): String? {
        map[imageUrl]?.let { return it }
        if (!imageUrl.startsWith("http", true)) return null
        return runCatching {
            val u = URI(imageUrl)
            if (u.scheme != null && u.host != null) "${u.scheme}://${u.host}/" else null
        }.getOrNull()
    }
}

/** Copies picked images/GIFs into app storage and prepares local or remote media for vision requests. */
class MediaStore(private val context: Context, private val http: OkHttpClient? = null) {
    private val dir = File(context.filesDir, "media").apply { mkdirs() }

    companion object {
        fun isRemote(path: String?): Boolean =
            path != null && (path.startsWith("http://", true) || path.startsWith("https://", true))

        fun isContentUri(path: String?): Boolean =
            path != null && path.startsWith("content://", true)

        fun isGif(path: String?): Boolean {
            if (path.isNullOrBlank()) return false
            val clean = path.substringBefore('?').lowercase()
            return clean.endsWith(".gif") || path.contains("tenor.com", true) || path.contains("giphy.com", true)
        }

        fun modelFor(path: String): Any = when {
            isRemote(path) -> path
            isContentUri(path) -> Uri.parse(path)
            else -> File(path)
        }
    }

    suspend fun importImage(uri: Uri, maxSide: Int = 1600): String? = withContext(Dispatchers.IO) {
        runCatching {
            val mime = context.contentResolver.getType(uri)?.lowercase() ?: ""
            // Keep animated GIFs intact without re-encoding to static JPEG.
            if (mime == "image/gif" || uri.toString().lowercase().endsWith(".gif")) {
                val file = File(dir, UUID.randomUUID().toString() + ".gif")
                context.contentResolver.openInputStream(uri)?.use { input ->
                    file.outputStream().use { input.copyTo(it) }
                }
                if (file.length() > 0) return@runCatching file.absolutePath
            }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (bounds.outWidth / sample > maxSide * 2 || bounds.outHeight / sample > maxSide * 2) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            var bmp = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
                ?: return@runCatching null
            val rotation = context.contentResolver.openInputStream(uri)?.use {
                when (ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            } ?: 0f
            bmp = scale(bmp, maxSide)
            if (rotation != 0f) {
                bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(rotation) }, true)
            }
            val file = File(dir, UUID.randomUUID().toString() + ".jpg")
            file.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 88, it) }
            file.absolutePath
        }.getOrNull()
    }

    private fun scale(bmp: Bitmap, maxSide: Int): Bitmap {
        val side = maxOf(bmp.width, bmp.height)
        if (side <= maxSide) return bmp
        val f = maxSide.toFloat() / side
        return Bitmap.createScaledBitmap(bmp, (bmp.width * f).toInt(), (bmp.height * f).toInt(), true)
    }

    /** JPEG base64 suitable for vision APIs (supports local files, content URIs, GIFs first frame, and remote URLs). */
    suspend fun base64ForVision(path: String, maxSide: Int = 1024): String? = withContext(Dispatchers.IO) {
        runCatching {
            val bmp = when {
                isRemote(path) -> {
                    val client = http ?: return@runCatching null
                    val req = Request.Builder().url(path)
                        .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                        .apply {
                            ImageRefererRegistry.refererFor(path)?.let { header("Referer", it) }
                        }
                        .build()
                    val bytes = client.newCall(req).execute().use { r ->
                        if (!r.isSuccessful) null else r.body?.bytes()
                    } ?: return@runCatching null
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                }
                isContentUri(path) -> context.contentResolver.openInputStream(Uri.parse(path))?.use {
                    BitmapFactory.decodeStream(it)
                }
                else -> BitmapFactory.decodeFile(path)
            } ?: return@runCatching null
            val scaled = scale(bmp, maxSide)
            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 82, out)
            Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        }.getOrNull()
    }

    /** Lists readable image document URIs from a user-selected SAF folder tree. */
    fun listLocalFolderImages(treeUriStr: String): List<String> {
        if (treeUriStr.isBlank()) return emptyList()
        return runCatching {
            val treeUri = Uri.parse(treeUriStr)
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
                treeUri,
                DocumentsContract.getTreeDocumentId(treeUri),
            )
            val out = mutableListOf<String>()
            context.contentResolver.query(
                childrenUri,
                arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_MIME_TYPE),
                null,
                null,
                null,
            )?.use { c ->
                val idIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val mimeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                while (c.moveToNext() && out.size < 200) {
                    if (idIdx < 0 || mimeIdx < 0) break
                    val mime = c.getString(mimeIdx)?.lowercase() ?: continue
                    if (mime.startsWith("image/") && mime != "image/svg+xml") {
                        out += DocumentsContract.buildDocumentUriUsingTree(treeUri, c.getString(idIdx)).toString()
                    }
                }
            }
            out
        }.getOrDefault(emptyList())
    }

    fun delete(path: String?) {
        if (path != null && !isRemote(path) && !isContentUri(path) && path.startsWith(dir.absolutePath)) {
            runCatching { File(path).delete() }
        }
    }

    /** Clears Coil's in-memory + disk image caches and all temporary cached files. */
    @OptIn(ExperimentalCoilApi::class)
    fun clearImageCache() {
        runCatching {
            val loader = context.imageLoader
            loader.memoryCache?.clear()
            loader.diskCache?.clear()
        }
        runCatching {
            context.cacheDir?.listFiles()?.forEach { f ->
                if (f.name != "image_cache") f.deleteRecursively()
            }
            context.externalCacheDir?.listFiles()?.forEach { it.deleteRecursively() }
        }
    }

    /** Removes all locally persisted bot avatars. */
    fun deleteAvatars() {
        runCatching { File(context.filesDir, "avatars").listFiles()?.forEach { it.deleteRecursively() } }
    }

    /** Wipes all saved user media, bot avatars, and every cached image on disk and in RAM. */
    fun deleteAll() {
        runCatching { dir.listFiles()?.forEach { it.deleteRecursively() } }
        deleteAvatars()
        clearImageCache()
    }
}
