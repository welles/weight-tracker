package dev.welles.weighttracker.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import android.util.LruCache
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.caverock.androidsvg.SVG
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Dish icons (SVG drawn by the server's AI) as bitmaps. The server only hands out sanitised icons; anything that still
 * cannot be drawn gives null, and no icon is shown.
 */
object SvgIcons {
    /** Larger than any icon the server accepts (8 KB): not worth parsing. */
    private const val MAX_CHARS = 16 * 1024

    private val cache = object : LruCache<Pair<String, Int>, Bitmap>(4 * 1024 * 1024) {
        override fun sizeOf(key: Pair<String, Int>, value: Bitmap) = value.allocationByteCount
    }

    /** Icons that could not be drawn, so they are not tried again on every frame. */
    private val failed = LruCache<Pair<String, Int>, Boolean>(64)

    fun cached(svg: String, sizePx: Int): Bitmap? = cache.get(svg to sizePx)

    /** [svg] as a square bitmap of [sizePx]; blocking, call it off the main thread. */
    fun render(svg: String, sizePx: Int): Bitmap? {
        val key = svg to sizePx
        cache.get(key)?.let { return it }
        if (sizePx <= 0 || sizePx > 1024 || svg.length > MAX_CHARS || failed.get(key) != null) return null
        val bitmap = try {
            val doc = SVG.getFromString(svg)
            Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888).also {
                doc.renderToCanvas(Canvas(it), RectF(0f, 0f, sizePx.toFloat(), sizePx.toFloat()))
            }
        } catch (e: Exception) {
            null
        } catch (e: OutOfMemoryError) {
            null // one icon must not take the app down
        } catch (e: StackOverflowError) {
            null // deeply nested groups
        }
        if (bitmap == null) failed.put(key, true) else cache.put(key, bitmap)
        return bitmap
    }
}

/**
 * The AI's icon of a dish. Without one, its space stays free so titles line up; while the server is still drawing it
 * ([pending]), a rounded field there breathes, like the notes app's placeholders.
 */
@Composable
fun MealIcon(icon: String?, pending: Boolean, modifier: Modifier = Modifier, size: Dp = 28.dp) {
    if (icon == null && pending) {
        IconPlaceholder(size, modifier)
        return
    }
    val px = with(LocalDensity.current) { size.roundToPx() }
    // Per icon and size (a cleared icon must not leave the old picture behind); rendered off the main thread and
    // cached, so the list scrolls without drawing SVG again.
    var bitmap by remember(icon, px) { mutableStateOf<ImageBitmap?>(icon?.let { SvgIcons.cached(it, px) }?.asImageBitmap()) }
    LaunchedEffect(icon, px) {
        if (icon != null && bitmap == null) bitmap = withContext(Dispatchers.Default) { SvgIcons.render(icon, px) }?.asImageBitmap()
    }
    val image = bitmap
    if (image != null) Image(image, contentDescription = null, modifier = modifier.size(size)) else Spacer(modifier.size(size))
}

@Composable
private fun IconPlaceholder(size: Dp, modifier: Modifier) {
    val alpha by rememberInfiniteTransition(label = "pending").animateFloat(
        initialValue = 1f, targetValue = .3f,
        animationSpec = infiniteRepeatable(tween(800), RepeatMode.Reverse), label = "pending",
    )
    Box(
        modifier.size(size).graphicsLayer { this.alpha = alpha }
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(28)),
    )
}
