package au.com.whiterabbit.secretsquirrels.transport.secure

import au.com.whiterabbit.secretsquirrels.attachments.SharedFile
import au.com.whiterabbit.secretsquirrels.transport.CallServers
import au.com.whiterabbit.secretsquirrels.transport.FetchedFile
import au.com.whiterabbit.secretsquirrels.transport.FileMove
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest

/**
 * Moves locked files to and from the relay in parts, so a dropped connection costs one part
 * and not the lot. Kept apart from messaging: a big photo must not hold up a text.
 */
internal class FileRelay(
    private val relay: RelayApi,
    private val pause: (Long) -> Unit = { Thread.sleep(it) }
) {
    fun put(handle: String, id: String, dropKey: String, locked: ByteArray): FileMove {
        val dropHash = MessageDigest.getInstance("SHA-256").digest(dropKey.toByteArray())
            .joinToString("") { "%02x".format(it) }
        for (part in 0 until SharedFile.partsFor(locked.size)) {
            val moved = attempt { relay.putPart(handle, id, part, dropHash, SharedFile.part(locked, part)) }
            if (moved != FileMove.DONE) return moved
        }
        return FileMove.DONE
    }

    fun get(handle: String, id: String, parts: Int): FetchedFile {
        val out = ByteArrayOutputStream()
        for (part in 0 until parts) {
            val moved = attempt {
                val bytes = relay.getPart(handle, id, part)
                if (bytes.size > SharedFile.PART_BYTES) throw RelayHttpException(400, "part_too_big")
                out.write(bytes)
            }
            if (moved != FileMove.DONE) return FetchedFile(moved)
        }
        return FetchedFile(FileMove.DONE, out.toByteArray())
    }

    fun drop(handle: String, id: String, dropKey: String): Boolean =
        runCatching { relay.dropFile(handle, id, dropKey) }.isSuccess

    fun callServers(handle: String): CallServers? = try {
        relay.callServers(handle)
    } catch (_: IOException) {
        null
    }

    private fun attempt(move: () -> Unit): FileMove {
        for (wait in RETRY_AFTER_MS) {
            try {
                move()
                return FileMove.DONE
            } catch (error: RelayHttpException) {
                when {
                    error.error == "file_limit" -> return FileMove.REFUSED
                    error.error == "file_unavailable" -> return FileMove.GONE
                    error.status == 401 || error.status == 404 -> return FileMove.LATER
                    error.status in 400..499 && error.status != 429 -> return FileMove.REFUSED
                }
            } catch (_: IOException) {
                // The connection dropped. Try this part again.
            }
            if (wait > 0) pause(wait)
        }
        return FileMove.LATER
    }

    private companion object {
        val RETRY_AFTER_MS = longArrayOf(1_000L, 4_000L, 0L)
    }
}
