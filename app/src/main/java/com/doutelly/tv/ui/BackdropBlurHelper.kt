package com.doutelly.tv.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.doutelly.tv.engine.DouyinWebEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

object BackdropBlurHelper {

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .build()
    }

    suspend fun loadBlurredCover(url: String): Bitmap? = withContext(Dispatchers.IO) {
        if (url.isBlank()) return@withContext null
        try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", DouyinWebEngine.DESKTOP_UA)
                .header("Referer", "https://www.douyin.com/")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val bytes = resp.body?.bytes() ?: return@withContext null
                val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
                val raw = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return@withContext null
                val small = Bitmap.createScaledBitmap(raw, 72, 128, true)
                if (small != raw) raw.recycle()
                fastBoxBlur(small, radius = 6)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun fastBoxBlur(src: Bitmap, radius: Int): Bitmap {
        val w = src.width
        val h = src.height
        val pix = IntArray(w * h)
        src.getPixels(pix, 0, w, 0, 0, w, h)
        val tmp = IntArray(w * h)

        repeat(2) {
            // Horizontal pass
            for (y in 0 until h) {
                var rSum = 0; var gSum = 0; var bSum = 0; var count = 0
                val rowOff = y * w
                for (x in -radius..radius) {
                    val cx = x.coerceIn(0, w - 1)
                    val c = pix[rowOff + cx]
                    rSum += (c shr 16) and 0xFF
                    gSum += (c shr 8) and 0xFF
                    bSum += c and 0xFF
                    count++
                }
                for (x in 0 until w) {
                    tmp[rowOff + x] = (0xFF shl 24) or ((rSum / count) shl 16) or ((gSum / count) shl 8) or (bSum / count)
                    val rem = pix[rowOff + (x - radius).coerceIn(0, w - 1)]
                    val add = pix[rowOff + (x + radius + 1).coerceIn(0, w - 1)]
                    rSum += ((add shr 16) and 0xFF) - ((rem shr 16) and 0xFF)
                    gSum += ((add shr 8) and 0xFF) - ((rem shr 8) and 0xFF)
                    bSum += (add and 0xFF) - (rem and 0xFF)
                }
            }
            // Vertical pass
            for (x in 0 until w) {
                var rSum = 0; var gSum = 0; var bSum = 0; var count = 0
                for (y in -radius..radius) {
                    val cy = y.coerceIn(0, h - 1)
                    val c = tmp[cy * w + x]
                    rSum += (c shr 16) and 0xFF
                    gSum += (c shr 8) and 0xFF
                    bSum += c and 0xFF
                    count++
                }
                for (y in 0 until h) {
                    pix[y * w + x] = (0xFF shl 24) or ((rSum / count) shl 16) or ((gSum / count) shl 8) or (bSum / count)
                    val rem = tmp[(y - radius).coerceIn(0, h - 1) * w + x]
                    val add = tmp[(y + radius + 1).coerceIn(0, h - 1) * w + x]
                    rSum += ((add shr 16) and 0xFF) - ((rem shr 16) and 0xFF)
                    gSum += ((add shr 8) and 0xFF) - ((rem shr 8) and 0xFF)
                    bSum += (add and 0xFF) - (rem and 0xFF)
                }
            }
        }
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(pix, 0, w, 0, 0, w, h)
        src.recycle()
        return out
    }
}
