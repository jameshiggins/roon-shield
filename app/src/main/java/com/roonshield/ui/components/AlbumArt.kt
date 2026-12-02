package com.roonshield.ui.components

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import com.roonshield.ui.theme.RoonSurfaceVariant
import com.roonshield.ui.theme.RoonTextSecondary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** In-memory cache of decoded album art, keyed by image_key + requested size. */
object AlbumArtCache {
    // Sized in KB of pixels, not entries: a dense grid of 2x2 mosaics shows 70+ small images at
    // once, which thrashed the old 64-entry cap and refetched art on every scroll.
    private val cache = object : LruCache<String, ImageBitmap>(96 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap) = (value.width * value.height * 4 / 1024).coerceAtLeast(1)
    }

    /** The art if it is already decoded and in memory: safe to call while composing, so a cover
     *  seen before is there in the first frame instead of arriving a frame or two later. */
    fun peek(imageKey: String, width: Int, height: Int): ImageBitmap? = cache.get("$imageKey@${width}x$height")

    suspend fun get(
        imageKey: String,
        width: Int,
        height: Int,
        fetch: suspend (String, Int, Int) -> ByteArray?,
    ): ImageBitmap? {
        val cacheKey = "$imageKey@${width}x$height"
        cache.get(cacheKey)?.let { return it }
        val bytes = fetch(imageKey, width, height) ?: return null
        val bitmap = withContext(Dispatchers.Default) {
            runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
        } ?: return null
        val img = bitmap.asImageBitmap()
        cache.put(cacheKey, img)
        return img
    }
}

@Composable
fun AlbumArt(
    imageKey: String?,
    sizePx: Int,
    modifier: Modifier = Modifier,
    showPlaceholder: Boolean = true,
    fetch: suspend (String, Int, Int) -> ByteArray?,
) {
    val key = imageKey?.takeIf { it.isNotEmpty() }
    val ready = remember(key, sizePx) { key?.let { AlbumArtCache.peek(it, sizePx, sizePx) } }
    // What is on screen. Art already in memory is there from the first frame; art that has to be
    // fetched fades in over a plain tile; and a change of cover keeps the old one up until the new
    // one is ready, so nothing blinks.
    var image by remember { mutableStateOf(ready) }
    var missing by remember { mutableStateOf(false) }
    val fade = remember { Animatable(1f) }
    LaunchedEffect(key, sizePx) {
        val next = ready ?: key?.let { AlbumArtCache.get(it, sizePx, sizePx, fetch) }
        missing = next == null
        if (next !== image) {
            if (image == null && ready == null && next != null) fade.snapTo(0f)
            image = next
            fade.animateTo(1f, tween(160))
        }
    }
    val bg = if (showPlaceholder) RoonSurfaceVariant else androidx.compose.ui.graphics.Color.Transparent
    Box(modifier = modifier.background(bg), contentAlignment = Alignment.Center) {
        val img = image
        when {
            img != null -> Image(
                bitmap = img,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().graphicsLayer { alpha = fade.value },
            )
            // Only for a record with no art, not one whose art is on its way.
            showPlaceholder && (key == null || missing) -> Icon(
                imageVector = Icons.Filled.MusicNote,
                contentDescription = null,
                tint = RoonTextSecondary,
            )
        }
    }
}
