package com.bradflaugher.pokersi.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bradflaugher.pokersi.engine.Card
import com.bradflaugher.pokersi.ui.pixel.CardFanArt
import com.bradflaugher.pokersi.ui.pixel.CrtOverlay
import com.bradflaugher.pokersi.ui.pixel.FeltColors
import com.bradflaugher.pokersi.ui.pixel.MarqueeFrame
import com.bradflaugher.pokersi.ui.pixel.PixelText
import com.bradflaugher.pokersi.ui.pixel.PixelTheme
import com.bradflaugher.pokersi.ui.pixel.PixelType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Brief retro-arcade cabinet boot screen shown once on cold launch while the
 * title art and background engine warm up, then fades smoothly into the
 * ready-to-tap title screen. Skipped in static renders and when `SKIP_TIPS`
 * is set.
 *
 * What is under it is live the moment it can be seen. It stays up while
 * [busy] (the engine is still starting: loading a model reads the whole file
 * and slows every thread of the app, so a menu shown mid-load ignores taps),
 * capped at [MAX_BOOT_MS] so a huge model never holds the menu up for long.
 * It takes taps only while [visible] (while it hides the menu), never during
 * its fade-out, and it does not call [onReady] until the UI thread is keeping
 * up with frames ([awaitSmoothFrames]), so it never lifts mid-stall.
 */
@Composable
fun BootOverlay(
    visible: Boolean,
    brainLabel: String,
    onReady: () -> Unit,
    modifier: Modifier = Modifier,
    busy: Boolean = false,
    minDisplayMs: Long = MIN_BOOT_MS,
    maxWaitMs: Long = MAX_BOOT_MS,
) {
    val palette = PixelTheme.palette
    val animated = PixelTheme.animated
    val latestBusy by rememberUpdatedState(busy)
    val latestOnReady by rememberUpdatedState(onReady)
    val progress = remember { Animatable(0.12f) }

    LaunchedEffect(visible, animated) {
        if (!visible) return@LaunchedEffect
        if (!animated) {
            latestOnReady()
            return@LaunchedEffect
        }
        val barJob = launch {
            progress.animateTo(0.88f, tween(durationMillis = minDisplayMs.toInt().coerceAtLeast(150), easing = LinearEasing))
        }
        val minHold = launch { delay(minDisplayMs) }
        // Cap the whole warm-up wait (art, engine start, model load) at [maxWaitMs] from boot start.
        withTimeoutOrNull(maxWaitMs.coerceAtLeast(minDisplayMs)) {
            withContext(Dispatchers.Default) {
                CardFanArt.fan(TITLE_ROYAL_FLUSH, palette = palette)
            }
            minHold.join()
            while (latestBusy) {
                delay(40L)
            }
            awaitSmoothFrames()
        }
        minHold.join()
        barJob.cancel()
        progress.snapTo(1f)
        latestOnReady()
    }

    val backdrop = FeltColors.forFelt(LocalTableFelt.current, isTable = false).dark
    val status = when {
        brainLabel.startsWith("LOADING", ignoreCase = true) -> "LOADING AI MODEL..."
        progress.value < 0.6f -> "SHUFFLING DECK..."
        else -> "WARMING UP CABINET..."
    }

    AnimatedVisibility(
        visible = visible && animated,
        exit = fadeOut(tween(FADE_OUT_MS)),
        modifier = modifier,
    ) {
        // Taps are consumed while booting, so no stray touch lands on the menu it hides. Once
        // boot is done the fade-out is only paint: the menu showing through takes every tap.
        val interaction = remember { MutableInteractionSource() }
        val shield = if (visible) {
            Modifier
                .clickable(interaction, indication = null) {}
                .semantics { contentDescription = "Loading Poker S.I." }
        } else {
            Modifier.clearAndSetSemantics { }
        }
        CrtOverlay(Modifier.fillMaxSize().background(backdrop).then(shield)) {
            Box(Modifier.fillMaxSize().safeDrawingPadding().padding(20.dp), contentAlignment = Alignment.Center) {
                MarqueeFrame(Modifier.widthIn(max = 360.dp).fillMaxWidth()) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        PixelText("POKER", style = PixelType.Banner, color = palette.yellow, shadowUnits = 2, fontSize = 36.sp)
                        PixelText("S.I.", style = PixelType.Banner, color = palette.hotPink, shadowUnits = 2, fontSize = 36.sp)
                        PixelText(
                            "PLAY POKER WITH A SUPER INTELLIGENCE",
                            style = PixelType.Small.copy(fontSize = 8.sp),
                            color = palette.white,
                            textAlign = TextAlign.Center,
                        )
                        VGap(4.dp)
                        PixelMeter(progress.value, palette.ledGreen, Modifier.fillMaxWidth(), height = 12.dp)
                        PixelText(
                            status,
                            style = PixelType.Small.copy(fontSize = 9.sp),
                            color = palette.yellow,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Suspends until [frames] frames in a row have each come within [lateMs] of the one before:
 * the UI thread is keeping up, so a tap on what the boot screen uncovers is handled at once.
 */
private suspend fun awaitSmoothFrames(frames: Int = 3, lateMs: Long = 50L) {
    var last = withFrameNanos { it }
    var smooth = 0
    while (smooth < frames) {
        val now = withFrameNanos { it }
        smooth = if (now - last <= lateMs * 1_000_000L) smooth + 1 else 0
        last = now
    }
}

private val TITLE_ROYAL_FLUSH: List<Card> by lazy { Card.parseList("Ts Js Qs Ks As") }
internal const val MIN_BOOT_MS = 550L
internal const val MAX_BOOT_MS = 10_000L
private const val FADE_OUT_MS = 220
