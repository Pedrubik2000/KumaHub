package kumahub.chardict

class ResizedImage(val bytes: ByteArray, val ext: String, val width: Int, val height: Int)

fun interface ImageResizer {
    fun resize(bytes: ByteArray): ResizedImage
}

object ImageSizes {
    const val MAX_WIDTH = 160
    const val MAX_HEIGHT = 200

    fun detectExtension(b: ByteArray): String {
        if (b.size >= 4) {
            fun at(i: Int) = b[i].toInt() and 0xFF
            if (at(0) == 0xFF && at(1) == 0xD8 && at(2) == 0xFF) return "jpg"
            if (at(0) == 0x89 && at(1) == 0x50 && at(2) == 0x4E && at(3) == 0x47) return "png"
            if (at(0) == 0x47 && at(1) == 0x49 && at(2) == 0x46) return "gif"
            if (at(0) == 0x52 && at(1) == 0x49 && at(2) == 0x46 && at(3) == 0x46 && b.size >= 12 &&
                at(8) == 0x57 && at(9) == 0x45 && at(10) == 0x42 && at(11) == 0x50
            ) return "webp"
        }
        return "jpg"
    }

    fun fileName(charId: String, ext: String) = "c$charId.$ext"

    fun fit(w: Int, h: Int): Pair<Int, Int> {
        if (w <= MAX_WIDTH && h <= MAX_HEIGHT) return w to h
        val scale = minOf(MAX_WIDTH.toDouble() / w, MAX_HEIGHT.toDouble() / h)
        return maxOf(1, Math.round(w * scale).toInt()) to maxOf(1, Math.round(h * scale).toInt())
    }
}
