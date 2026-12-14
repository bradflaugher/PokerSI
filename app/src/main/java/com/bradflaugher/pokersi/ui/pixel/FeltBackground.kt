package com.bradflaugher.pokersi.ui.pixel

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.core.graphics.createBitmap
import com.bradflaugher.pokersi.game.TableFelt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sqrt

/** Five felt tones, darkest (the table's edge) to lightest (under the lamp). */
@Immutable
data class FeltColors(val deep: Color, val dark: Color, val mid: Color, val light: Color, val lamp: Color) {
    internal val tones: List<Color> get() = listOf(deep, dark, mid, light, lamp)

    companion object {
        /** The card table: classic casino green. */
        val Table = FeltColors(
            deep = Color(0xFF021C15),
            dark = Color(0xFF053324),
            mid = Color(0xFF0A4C34),
            light = Color(0xFF106444),
            lamp = Color(0xFF187C53),
        )

        /** The lobby (title, menus): a deeper green, so buttons and the marquee pop. */
        val Lobby = FeltColors(
            deep = Color(0xFF01140F),
            dark = Color(0xFF03261B),
            mid = Color(0xFF073A29),
            light = Color(0xFF0C4E37),
            lamp = Color(0xFF136346),
        )

        /** High-roller crimson velvet table felt. */
        val CrimsonTable = FeltColors(
            deep = Color(0xFF1A0309),
            dark = Color(0xFF300712),
            mid = Color(0xFF4A0E1E),
            light = Color(0xFF63162A),
            lamp = Color(0xFF7D2038),
        )
        val CrimsonLobby = FeltColors(
            deep = Color(0xFF120206),
            dark = Color(0xFF23050D),
            mid = Color(0xFF360A16),
            light = Color(0xFF4B1020),
            lamp = Color(0xFF62182C),
        )

        /** Midnight Monte Carlo sapphire table felt. */
        val RoyalTable = FeltColors(
            deep = Color(0xFF030E20),
            dark = Color(0xFF081C3B),
            mid = Color(0xFF102C58),
            light = Color(0xFF183D74),
            lamp = Color(0xFF225092),
        )
        val RoyalLobby = FeltColors(
            deep = Color(0xFF020916),
            dark = Color(0xFF06142B),
            mid = Color(0xFF0B2042),
            light = Color(0xFF112E5C),
            lamp = Color(0xFF193E78),
        )

        /** Smoky parlor amethyst / plum velvet felt. */
        val VelvetTable = FeltColors(
            deep = Color(0xFF12051F),
            dark = Color(0xFF220B38),
            mid = Color(0xFF341354),
            light = Color(0xFF481D70),
            lamp = Color(0xFF5D298C),
        )
        val VelvetLobby = FeltColors(
            deep = Color(0xFF0C0315),
            dark = Color(0xFF19082A),
            mid = Color(0xFF270E40),
            light = Color(0xFF371658),
            lamp = Color(0xFF481F70),
        )

        /** The table or lobby [FeltColors] for [felt]. */
        fun forFelt(felt: TableFelt, isTable: Boolean): FeltColors = when (felt) {
            TableFelt.GREEN -> if (isTable) Table else Lobby
            TableFelt.CRIMSON -> if (isTable) CrimsonTable else CrimsonLobby
            TableFelt.ROYAL -> if (isTable) RoyalTable else RoyalLobby
            TableFelt.VELVET -> if (isTable) VelvetTable else VelvetLobby
        }
    }

    /**
     * High contrast felt: every tone pulled most of the way to [dark], so
     * the cloth reads as one deep green behind text, with only a hint of
     * lamp and nap.
     */
    fun quiet(): FeltColors = FeltColors(
        deep = lerp(deep, dark, 0.5f),
        dark = dark,
        mid = lerp(mid, dark, 0.7f),
        light = lerp(light, dark, 0.7f),
        lamp = lerp(lamp, dark, 0.7f),
    )
}

/**
 * The green baize every screen sits on, as pixel art: a lamp-lit centre
 * falling off to a shadowed rail on every edge, with the odd fleck of
 * lint, ordered-dithered into five tones with a twill matrix (so the
 * gradient shows the cloth's diagonal nap) and drawn at chrome-pixel resolution with
 * no smoothing. It's rendered once per size and cached, so it costs nothing
 * per frame.
 *
 * With a high contrast palette the felt is [FeltColors.quiet].
 *
 * @param pixelSize size of one felt pixel; defaults to 2 chrome pixels.
 */
@Composable
fun FeltBackground(
    modifier: Modifier = Modifier,
    colors: FeltColors = FeltColors.Table,
    pixelSize: Dp? = null,
    content: @Composable () -> Unit = {},
) {
    val unit = LocalPixelUnit.current
    val felt = if (LocalPixelPalette.current.highContrast) colors.quiet() else colors
    val animated = PixelTheme.animated
    if (!animated) {
        // Static renders (screenshots, previews) draw the felt synchronously so it is always in frame 1.
        Box(
            modifier.drawWithCache {
                val block = max(1f, pixelSize?.toPx()?.let { floor(it) } ?: (unit * 2f))
                val w = ceil(size.width / block).toInt().coerceAtLeast(1)
                val h = ceil(size.height / block).toInt().coerceAtLeast(1)
                val image = FeltArt.render(w, h, felt)
                onDrawBehind { drawPixelArt(image, IntOffset.Zero, block.toInt()) }
            },
        ) { content() }
        return
    }
    BoxWithConstraints(modifier) {
        val density = LocalDensity.current
        val block = max(1f, pixelSize?.let { with(density) { floor(it.toPx()) } } ?: (unit * 2f))
        val w = ceil(constraints.maxWidth / block).toInt().coerceAtLeast(1)
        val h = ceil(constraints.maxHeight / block).toInt().coerceAtLeast(1)
        val cached = remember(w, h, felt) { FeltArt.renderIfCached(w, h, felt) }
        val image by produceState(initialValue = cached, w, h, felt) {
            value = FeltArt.renderIfCached(w, h, felt)
                ?: withContext(Dispatchers.Default) { FeltArt.render(w, h, felt) }
        }
        Box(
            Modifier.matchParentSize().drawBehind {
                val bmp = image
                if (bmp != null) drawPixelArt(bmp, IntOffset.Zero, block.toInt()) else drawRect(felt.mid)
            },
        ) { content() }
    }
}

/** The felt texture, one pixel per felt block. */
object FeltArt {
    private val cache = ArtCache<Any>(6)

    /**
     * A 4x4 "twill" dither: thresholds climb diagonal by diagonal (and in
     * a Bayer-like order along each one), so the lamp's gradient resolves
     * into fine diagonal ribs like the nap of baize instead of a
     * cross-hatch, in 16 levels so there are no contour rings.
     */
    private val TWILL = FloatArray(16) { i ->
        val x = i % 4
        val y = i / 4
        val t = 4 * ((x + y) % 4) + intArrayOf(0, 2, 1, 3)[x]
        (t + 0.5f) / 16f
    }

    /** Felt tone (0..1) at block (x, y) of a w x h field, before dithering. */
    fun shade(x: Int, y: Int, w: Int, h: Int): Float {
        // Lamp: an ellipse of light a little above centre, like a lamp over the table.
        val dx = (x + 0.5f) / w - 0.5f
        val dy = ((y + 0.5f) / h - 0.42f) * (h.toFloat() / w).coerceAtMost(1.8f) * 0.75f
        val d = sqrt(dx * dx + dy * dy) / 0.75f
        val lamp = (1f - d * d).coerceIn(0f, 1f)
        // The rail: every edge falls off into shadow over the last few percent.
        val ex = minOf(x + 0.5f, w - x - 0.5f) / w
        val ey = minOf(y + 0.5f, h - y - 0.5f) / w
        val edge = (minOf(ex, ey) / 0.09f).coerceAtMost(1f)
        var v = (0.10f + lamp * 0.80f) * (0.55f + 0.45f * edge)
        // A rare fleck of lint.
        if (hash(x, y) > 0.985f) v += 0.12f
        return v.coerceIn(0f, 1f)
    }

    /** Cached felt bitmap if already rendered, else null (never blocks). */
    fun renderIfCached(w: Int, h: Int, colors: FeltColors): ImageBitmap? = cache.getIfPresent(listOf(w, h, colors))

    /** The texture as a bitmap, w x h felt blocks. */
    fun render(w: Int, h: Int, colors: FeltColors): ImageBitmap = cache.getOrPut(listOf(w, h, colors)) {
        // The five tones plus the midpoints between them: smaller steps keep
        // the twill a soft nap rather than a hard stripe.
        val base5 = colors.tones
        val tones = base5.flatMapIndexed { i, c -> if (i == 0) listOf(c) else listOf(lerp(base5[i - 1], c, 0.5f), c) }.map { it.toArgb() }
        val steps = tones.size - 1
        val px = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val v = shade(x, y, w, h) * steps
            val base = floor(v).toInt()
            val frac = v - base
            val k = if (frac > TWILL[(y and 3) * 4 + (x and 3)]) base + 1 else base
            px[y * w + x] = tones[k.coerceIn(0, steps)]
        }
        createBitmap(w, h).also { it.setPixels(px, 0, w, 0, 0, w, h) }.asImageBitmap()
    }

    /** A cheap deterministic hash to [0, 1). */
    private fun hash(x: Int, y: Int): Float {
        var n = x * 374761393 + y * 668265263
        n = (n xor (n ushr 13)) * 1274126177
        n = n xor (n ushr 16)
        return (n and 0xFFFF) / 65536f
    }
}
