package ai.silksocial.app.data.repo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.util.Base64
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

/** Copies picked images/GIFs into app storage and prepares local or remote media for vision requests. */
class MediaStore(private val context: Context, private val http: OkHttpClient? = null) {
    private val dir = File(context.filesDir, "media").apply { mkdirs() }

    companion object {
        fun isRemote(path: String?): Boolean =
            path != null && (path.startsWith("http://", true) || path.startsWith("https://", true))

        fun isGif(path: String?): Boolean {
            if (path.isNullOrBlank()) return false
            val clean = path.substringBefore('?').lowercase()
            return clean.endsWith(".gif") || path.contains("tenor.com", true) || path.contains("giphy.com", true)
        }

        fun modelFor(path: String): Any = if (isRemote(path)) path else File(path)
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

    /** JPEG base64 suitable for vision APIs (supports local files, GIFs first frame, and remote URLs). */
    suspend fun base64ForVision(path: String, maxSide: Int = 1024): String? = withContext(Dispatchers.IO) {
        runCatching {
            val bmp = if (isRemote(path)) {
                val client = http ?: return@runCatching null
                val req = Request.Builder().url(path)
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                    .build()
                val bytes = client.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) null else r.body?.bytes()
                } ?: return@runCatching null
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            } else {
                BitmapFactory.decodeFile(path)
            } ?: return@runCatching null
            val scaled = scale(bmp, maxSide)
            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 82, out)
            Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        }.getOrNull()
    }

    fun delete(path: String?) {
        if (path != null && !isRemote(path) && path.startsWith(dir.absolutePath)) runCatching { File(path).delete() }
    }

    fun deleteAll() {
        runCatching { dir.listFiles()?.forEach { it.delete() } }
        runCatching { File(context.filesDir, "avatars").listFiles()?.forEach { it.delete() } }
    }
}
