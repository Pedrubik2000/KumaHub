package kumahub.srs

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection

object SignedDownload {
    sealed interface Result {
        data object Done : Result
        data class Refused(val code: Int) : Result
        data object Failed : Result
    }

    fun fetch(
        part: File,
        attempts: Int,
        onBytes: (bytes: Long, total: Long) -> Unit = { _, _ -> },
        log: (String) -> Unit = {},
        open: (from: Long) -> HttpURLConnection,
    ): Result {
        repeat(attempts) {
            val from = part.length()
            try {
                val c = open(from)
                val total = when (c.responseCode) {
                    200 -> c.getHeaderField("Content-Length")?.toLongOrNull() ?: -1
                    206 -> c.getHeaderField("Content-Range")?.substringAfter('/')?.toLongOrNull() ?: -1
                    416 -> {
                        if (c.getHeaderField("Content-Range")?.substringAfter('/')?.toLongOrNull() == from) return Result.Done
                        part.delete()
                        return@repeat
                    }
                    else -> return Result.Refused(c.responseCode)
                }
                val append = c.responseCode == 206
                if (!append) part.delete()
                if (append) log("resuming at $from of $total")
                RandomAccessFile(part, "rw").use { raf ->
                    raf.seek(if (append) from else 0)
                    val buf = ByteArray(64 * 1024)
                    c.inputStream.use { i ->
                        while (true) {
                            val n = i.read(buf)
                            if (n < 0) break
                            raf.write(buf, 0, n)
                            onBytes(raf.filePointer, total)
                        }
                    }
                }
                if (total < 0 || part.length() == total) return Result.Done
            } catch (e: IOException) {
                log("interrupted at ${part.length()}: $e")
            }
        }
        return Result.Failed
    }
}
