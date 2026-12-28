package au.com.whiterabbit.secretsquirrels.attachments

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import androidx.exifinterface.media.ExifInterface
import au.com.whiterabbit.secretsquirrels.Formatting
import au.com.whiterabbit.secretsquirrels.VaultData
import au.com.whiterabbit.secretsquirrels.messaging.MsgKind
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Bounded media decoding/import/export used by chat and avatar screens. */
object MediaFiles {
    private const val VOICE_MIME = "audio/aac"

    fun decodeThumbnail(bytes: ByteArray, maxPx: Int): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (bounds.outWidth / sample > maxPx || bounds.outHeight / sample > maxPx) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        } catch (e: Exception) {
            null
        }
    }

    fun displayName(context: Context, uri: Uri): String? {
        return try {
            val cursor = context.contentResolver.query(
                uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null
            ) ?: return null
            try {
                if (!cursor.moveToFirst()) return null
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) cursor.getString(idx) else null
            } finally {
                cursor.close()
            }
        } catch (e: Exception) {
            null
        }
    }

    @Throws(IOException::class)
    fun readLimited(context: Context, uri: Uri, maxBytes: Int): ByteArray {
        val input = context.contentResolver.openInputStream(uri) ?: throw IOException("no stream")
        try {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0
            while (true) {
                val read = input.read(buf)
                if (read < 0) break
                total += read
                if (total > maxBytes) throw IOException("too large")
                out.write(buf, 0, read)
            }
            return out.toByteArray()
        } finally {
            input.close()
        }
    }

    /** Decodes, orients, centre-crops to a square 512 px and re-encodes as JPEG, stripping metadata. */
    fun prepareAvatarPhoto(context: Context, uri: Uri): ByteArray? {
        return try {
            val oriented = decodeUpright(context, uri, 1024) ?: return null
            val side = minOf(oriented.width, oriented.height)
            if (side <= 0) return null
            val cropped = Bitmap.createBitmap(oriented, (oriented.width - side) / 2, (oriented.height - side) / 2, side, side)
            jpeg(cropped.scale(512, 512))
        } catch (e: Exception) {
            null
        }
    }

    /**
     * A photo ready to send: upright, no longer than [SEND_PX] on its long side, and freshly
     * encoded so the place and time the camera wrote into it are gone. Null if it is not a
     * picture this phone can read.
     */
    fun preparePhoto(context: Context, uri: Uri): ByteArray? {
        return try {
            val upright = decodeUpright(context, uri, SEND_PX * 2 - 1) ?: return null
            val longest = maxOf(upright.width, upright.height)
            val sized = if (longest <= SEND_PX) upright else upright.scale(
                (upright.width.toLong() * SEND_PX / longest).toInt().coerceAtLeast(1),
                (upright.height.toLong() * SEND_PX / longest).toInt().coerceAtLeast(1)
            )
            jpeg(sized)
        } catch (e: Exception) {
            null
        }
    }

    private const val SEND_PX = 2048

    private fun jpeg(picture: Bitmap): ByteArray {
        val solid = if (!picture.hasAlpha()) picture else createBitmap(picture.width, picture.height).also {
            // JPEG has no see-through, and without this it would come out black.
            it.eraseColor(android.graphics.Color.WHITE)
            Canvas(it).drawBitmap(picture, 0f, 0f, null)
        }
        val out = ByteArrayOutputStream()
        solid.compress(Bitmap.CompressFormat.JPEG, 85, out)
        return out.toByteArray()
    }

    private fun decodeUpright(context: Context, uri: Uri, maxPx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        if (bounds.outWidth.toLong() * bounds.outHeight.toLong() > 250_000_000L) return null
        var sample = 1
        while (bounds.outWidth / sample > maxPx || bounds.outHeight / sample > maxPx) sample *= 2
        val decoded = context.contentResolver.openInputStream(uri)?.use { input ->
            BitmapFactory.decodeStream(input, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: return null
        val orientation = try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                ExifInterface(input).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            } ?: ExifInterface.ORIENTATION_NORMAL
        } catch (e: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
        }
        return if (matrix.isIdentity) decoded
        else Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
    }

    fun writeMediaZip(
        context: Context,
        uri: Uri,
        snapshot: VaultData,
        readMedia: (String) -> ByteArray?,
    ) {
        val out = context.contentResolver.openOutputStream(uri) ?: throw IOException("no output stream")
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("README.txt"))
            zip.write(
                ("Secret Squirrel media export\n" +
                    "Saved: ${Formatting.fullTimestamp(System.currentTimeMillis())}\n" +
                    "These files are not protected by Secret Squirrel's encryption.\n").toByteArray(Charsets.UTF_8)
            )
            zip.closeEntry()
            val index = StringBuilder()
            index.append("Secret Squirrel media index\n\n")
            var count = 0
            for (chat in snapshot.chats) {
                val contact = snapshot.contactById(chat.contactId)
                for (m in chat.messages) {
                    if (m.mediaId.isBlank()) continue
                    val bytes = readMedia(m.mediaId) ?: continue
                    val ext = when {
                        m.fileName.contains('.') -> m.fileName.substringAfterLast('.').take(8).filter { it.isLetterOrDigit() }
                        m.kind == MsgKind.VOICE && m.mime == VOICE_MIME -> "aac"
                        m.kind == MsgKind.VOICE -> "m4a"
                        m.kind == MsgKind.PHOTO -> "jpg"
                        else -> "bin"
                    }.ifBlank { "bin" }
                    val safeContact = (contact?.handle ?: "unknown").removePrefix("#").replace(Regex("[^a-zA-Z0-9_-]"), "_")
                    val entryName = "media/${safeContact}_${m.timestamp}_${m.id.take(8)}.$ext"
                    zip.putNextEntry(ZipEntry(entryName))
                    zip.write(bytes)
                    zip.closeEntry()
                    index.append("$entryName | ${m.kind} | ${contact?.label() ?: "Unknown"} | ${Formatting.fullTimestamp(m.timestamp)}\n")
                    count++
                }
            }
            zip.putNextEntry(ZipEntry("media-index.txt"))
            zip.write(index.toString().toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            if (count == 0) {
                zip.putNextEntry(ZipEntry("media/EMPTY.txt"))
                zip.write("No stored media found on this phone.\n".toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
    }
}
