package dev.pixel.capsule

import android.os.Handler
import android.os.Looper
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

object Net {
    private const val LIMIT = 2_000_000
    private val io = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())

    fun get(url: String): String {
        val link = URL(url).openConnection() as HttpURLConnection
        try {
            link.connectTimeout = 4000
            link.readTimeout = 6000
            link.instanceFollowRedirects = false
            link.useCaches = false
            link.setRequestProperty("User-Agent", "PixelCapsule")
            if (link.responseCode != 200) throw IOException("HTTP ${link.responseCode}")
            val body = link.inputStream.use { it.readNBytes(LIMIT + 1) }
            if (body.size > LIMIT) throw IOException("Response too large")
            return body.toString(Charsets.UTF_8)
        } finally { link.disconnect() }
    }

    fun <T> run(work: () -> T, done: (Result<T>) -> Unit) = io.execute {
        val result = runCatching(work)
        main.post { done(result) }
    }
}
