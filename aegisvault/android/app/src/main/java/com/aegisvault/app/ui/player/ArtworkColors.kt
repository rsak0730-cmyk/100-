package com.aegisvault.app.ui.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import androidx.compose.ui.graphics.Color
import coil.Coil
import coil.request.ImageRequest
import coil.request.allowHardware
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Dominant-color extraction for the player's liquid backdrop.
 *
 * Loads a tiny (48px, software) copy of the decrypted cover through the
 * shared Coil loader — so it reuses the memory/disk cache and never fetches
 * twice — downscales to 24x24, and returns a saturation-weighted average
 * colour. Results are memoised per artwork URI (bounded), so scrubbing
 * between tracks does not re-decode the same cover every time the screen
 * recomposes.
 */
object ArtworkDominantColors {

    private const val MAX_CACHED = 32

    private val cache = mutableMapOf<String, Color>()

    suspend fun dominant(context: Context, artworkUri: String): Color? {
        synchronized(cache) { cache[artworkUri]?.let { return it } }
        val color = withContext(Dispatchers.IO) {
            runCatching { extract(context, artworkUri) }.getOrNull()
        } ?: return null
        synchronized(cache) {
            if (cache.size >= MAX_CACHED) {
                cache.remove(cache.keys.first())
            }
            cache[artworkUri] = color
        }
        return color
    }

    private suspend fun extract(context: Context, artworkUri: String): Color? {
        val result = Coil.imageLoader(context).execute(
            ImageRequest.Builder(context)
                .data(artworkUri)
                .size(48)
                .allowHardware(false)
                .build(),
        )
        val bitmap = (result.drawable as? BitmapDrawable)?.bitmap ?: return null
        val scaled = Bitmap.createScaledBitmap(bitmap, 24, 24, true)

        var weightSum = 0.0
        var rSum = 0.0
        var gSum = 0.0
        var bSum = 0.0
        for (x in 0 until scaled.width) {
            for (y in 0 until scaled.height) {
                val pixel = scaled.getPixel(x, y)
                val r = android.graphics.Color.red(pixel)
                val g = android.graphics.Color.green(pixel)
                val b = android.graphics.Color.blue(pixel)
                val max = maxOf(r, g, b)
                val min = minOf(r, g, b)
                // Skip near-black pixels (usually cover backgrounds); weight
                // the rest by saturation so the backdrop feels like the art.
                if (max < 28) continue
                val saturation = if (max == 0) 0.0 else (max - min).toDouble() / max
                val weight = 0.25 + saturation * 2.0
                weightSum += weight
                rSum += r * weight
                gSum += g * weight
                bSum += b * weight
            }
        }
        if (weightSum == 0.0) return null
        return Color(
            red = (rSum / weightSum / 255.0).toFloat(),
            green = (gSum / weightSum / 255.0).toFloat(),
            blue = (bSum / weightSum / 255.0).toFloat(),
        )
    }
}
