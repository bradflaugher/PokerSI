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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
 * is set; capped at [MAX_BOOT_MS] so a large model never holds up the menu.
 */
@Composable
fun BootOverlay(
    visible: Boolean,
    brainLabel: String,
    onReady: () -> Unit,
    modifier: Modifier = Modifier,
    minDisplayMs: Long = MIN_BOOT_MS,
    maxWaitMs: Long = MAX_BOOT_MS,
) {
    val palette = PixelTheme.palette
    val animated = PixelTheme.animated
    val latestLabel by rememberUpdatedState(brainLabel)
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
        // Pre-render the title screen's royal flush fan off the main thread so it is cached before fade-out.
        withContext(Dispatchers.Default) {
            CardFanArt.fan(TITLE_ROYAL_FLUSH, palette = palette)
        }
        minHold.join()
        // Give a fast model load a short extra window to finish, capped strictly at [maxWaitMs].
        val extraBudget = (maxWaitMs - minDisplayMs).coerceAtLeast(0L)
        if (extraBudget > 0L) {
            withTimeoutOrNull(extraBudget) {
                while (latestLabel.startsWith("LOADING", ignoreCase = true)) {
                    delay(40L)
                }
            }
        }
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
        CrtOverlay(
            Modifier
                .fillMaxSize()
                .background(backdrop)
                // Consume taps while booting so no stray touch lands on the title screen underneath.
                .clickable(remember { MutableInteractionSource() }, indication = null) {}
                .semantics { contentDescription = "Loading Poker S.I." },
        ) {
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

private val TITLE_ROYAL_FLUSH: List<Card> by lazy { Card.parseList("Ts Js Qs Ks As") }
internal const val MIN_BOOT_MS = 550L
internal const val MAX_BOOT_MS = 1_500L
private const val FADE_OUT_MS = 220
