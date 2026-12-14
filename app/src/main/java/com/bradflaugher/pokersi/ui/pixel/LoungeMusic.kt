package com.bradflaugher.pokersi.ui.pixel

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import com.bradflaugher.pokersi.game.MusicTrack
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/**
 * Streaming background music player for PokerSI's procedural casino lounge loop.
 * Renders the 16-bar jazz loop once on a background thread, then streams it into
 * an [AudioTrack] while [enabled] and [playing] (app in foreground). Smoothly
 * fades in and out so toggling or backgrounding never clicks, and releases the
 * track whenever paused or disabled. Every failure is caught and logged.
 */
class LoungeMusic(
    @Volatile private var enabled: Boolean = true,
    @Volatile private var volume: Float = 1f,
    @Volatile private var playing: Boolean = true,
    @Volatile private var track: MusicTrack = MusicTrack.LOUNGE,
) : AutoCloseable {
    private val cache = ConcurrentHashMap<MusicTrack, ShortArray>()
    @Volatile private var thread: Thread? = null
    @Volatile private var closed = false
    @Volatile private var broken = false
    @Volatile private var cursor = 0

    @Synchronized
    fun update(enabled: Boolean, volume: Float, playing: Boolean, track: MusicTrack = this.track) {
        this.enabled = enabled
        this.volume = volume
        this.playing = playing
        this.track = track
        if (enabled && playing && !closed && !broken) {
            ensureThread()
        }
    }

    override fun close() {
        closed = true
        thread?.interrupt()
    }

    private fun fail(t: Throwable) {
        broken = true
        try { Log.w("PokerSI", "Music disabled: $t") } catch (_: Throwable) { }
    }

    @Synchronized
    private fun ensureThread() {
        if (thread?.isAlive == true || closed || broken) return
        thread = Thread({ runLoop() }, "PokerSI-music").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY
            start()
        }
    }

    private fun runLoop() {
        var audioTrack: AudioTrack? = null
        try {
            var currentTrack = track
            if (!cache.containsKey(currentTrack)) {
                // Brief grace period + low priority during one-time PCM synthesis so cold launch stays responsive.
                Thread.sleep(STARTUP_SYNTH_DELAY_MS)
                if (closed || !enabled || !playing) return
            }
            var pcm = renderCached(currentTrack)
            if (pcm.isEmpty() || closed || !enabled || !playing) return
            val chunk = ShortArray(CHUNK)
            var fade = 0f
            audioTrack = newTrack().also { it.play() }
            while (!closed) {
                val active = enabled && playing
                if (!active && fade <= 0.001f) break
                val wantedTrack = track
                if (wantedTrack != currentTrack) {
                    currentTrack = wantedTrack
                    pcm = renderCached(currentTrack)
                    cursor = 0
                    fade = 0f
                }
                val targetGain = if (active) volume.coerceIn(0f, 1f) else 0f
                val step = if (active) FADE_STEP else -FADE_STEP
                var pos = cursor % pcm.size
                for (i in 0 until CHUNK) {
                    fade = (fade + step).coerceIn(0f, 1f)
                    val g = fade * targetGain
                    chunk[i] = (pcm[pos] * g).toInt().coerceIn(-32767, 32767).toShort()
                    pos++
                    if (pos >= pcm.size) pos = 0
                }
                cursor = pos
                val written = audioTrack.write(chunk, 0, CHUNK)
                if (written < 0) {
                    fail(IllegalStateException("AudioTrack.write returned $written"))
                    break
                }
            }
        } catch (_: InterruptedException) {
        } catch (t: Throwable) {
            fail(t)
        } finally {
            try { audioTrack?.stop(); audioTrack?.release() } catch (_: Throwable) { }
            synchronized(this) {
                if (thread === Thread.currentThread()) {
                    thread = null
                    if (enabled && playing && !closed && !broken) ensureThread()
                }
            }
        }
    }

    private fun renderCached(track: MusicTrack): ShortArray {
        cache[track]?.let { return it }
        val current = Thread.currentThread()
        val prev = current.priority
        current.priority = Thread.MIN_PRIORITY
        return try {
            cache.getOrPut(track) { LoungeSynth.renderLoop(track) }
        } finally {
            current.priority = prev
        }
    }

    private fun newTrack(): AudioTrack {
        val min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        return AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_GAME)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(max(min, CHUNK * 8))
            .build()
    }

    companion object {
        const val RATE = ChiptuneSound.RATE
        private const val CHUNK = 1024
        private const val STARTUP_SYNTH_DELAY_MS = 250L
        // ~90 ms fade in/out at 22050 Hz.
        private const val FADE_STEP = 1f / (RATE * 0.09f)
    }
}

/** Remembers a [LoungeMusic] player for the app, releasing it on dispose. */
@Composable
fun rememberLoungeMusic(enabled: Boolean, volume: Float, playing: Boolean, track: MusicTrack = MusicTrack.LOUNGE) {
    val music = remember { LoungeMusic(enabled, volume, playing, track) }
    LaunchedEffect(enabled, volume, playing, track) {
        music.update(enabled, volume, playing, track)
    }
    DisposableEffect(music) {
        onDispose { music.close() }
    }
}

/**
 * Pure-math procedural synth for PokerSI's casino lounge music: a 16-bar swung
 * D-Dorian jazz loop (~42 s) with warm upright bass, mellow electric piano
 * chords, brushed ride cymbal, and a sparse late-night lounge lead. All notes
 * wrap seamlessly across the loop boundary. Pure Kotlin, unit-testable on JVM.
 */
object LoungeSynth {
    const val RATE = LoungeMusic.RATE
    private const val BPM = 92.0
    private const val BARS = 16
    private const val BEATS_PER_BAR = 4
    private val BEAT = (RATE * 60.0 / BPM).toInt()
    private val BAR = BEAT * BEATS_PER_BAR
    val LOOP_SAMPLES: Int = BAR * BARS
    // Relaxed triplet-style jazz swing offbeat (~64% through the beat).
    private val SWING = (BEAT * 0.64).toInt()

    // 16-bar smoky casino jazz progression in D Dorian / D minor:
    //   A:  Dm9 | G13 | Dm9 | G13 | Bbmaj7 | A7#5 | Dm9 | A7alt
    //   A': Gm9 | C13 | Fmaj7 | Bbmaj7 | Em7b5 | A7 | Dm9 | A7alt
    private val chords: List<IntArray> = listOf(
        intArrayOf(50, 53, 57, 60, 64), // Dm9   (D3 F3 A3 C4 E4)
        intArrayOf(47, 53, 57, 60, 64), // G13   (B2 F3 A3 C4 E4)
        intArrayOf(50, 53, 57, 60, 64), // Dm9
        intArrayOf(47, 53, 57, 60, 64), // G13
        intArrayOf(46, 53, 57, 62),     // Bbmaj7 (Bb2 F3 A3 D4)
        intArrayOf(45, 52, 55, 61, 65), // A7#5  (A2 E3 G3 C#4 F4)
        intArrayOf(50, 53, 57, 60, 64), // Dm9
        intArrayOf(45, 55, 61, 63),     // A7b5  (A2 G3 C#4 Eb4)

        intArrayOf(43, 50, 53, 58, 62), // Gm9   (G2 D3 F3 Bb3 D4)
        intArrayOf(48, 52, 58, 62, 65), // C13   (C3 E3 Bb3 D4 F4)
        intArrayOf(45, 52, 57, 60, 64), // Fmaj7 (A2 E3 A3 C4 E4)
        intArrayOf(46, 53, 57, 62),     // Bbmaj7
        intArrayOf(52, 55, 58, 62),     // Em7b5 (E3 G3 Bb3 D4)
        intArrayOf(45, 55, 61, 64),     // A7    (A2 G3 C#4 E4)
        intArrayOf(50, 53, 57, 60, 64), // Dm9
        intArrayOf(45, 55, 61, 63),     // A7alt
    )

    // Walking upright bass: 4 quarter-note MIDI pitches per bar.
    private val bassLine: List<IntArray> = listOf(
        intArrayOf(38, 41, 45, 44), // Dm9 -> approach G
        intArrayOf(43, 47, 45, 40), // G13 -> approach D
        intArrayOf(38, 41, 45, 48), // Dm9
        intArrayOf(43, 45, 47, 45), // G13 -> approach Bb
        intArrayOf(46, 45, 43, 41), // Bbmaj7
        intArrayOf(45, 43, 41, 40), // A7#5 -> approach D
        intArrayOf(38, 45, 43, 41), // Dm9
        intArrayOf(45, 40, 43, 44), // A7 -> approach G

        intArrayOf(43, 46, 50, 49), // Gm9 -> approach C
        intArrayOf(48, 46, 43, 40), // C13 -> approach F
        intArrayOf(41, 45, 48, 47), // Fmaj7 -> approach Bb
        intArrayOf(46, 45, 43, 41), // Bbmaj7 -> approach E
        intArrayOf(40, 43, 46, 44), // Em7b5 -> approach A
        intArrayOf(45, 43, 41, 40), // A7 -> approach D
        intArrayOf(38, 41, 45, 48), // Dm9
        intArrayOf(45, 43, 40, 37), // A7alt -> chromatic lead back to D3 (38)
    )

    // Sparse, smoky lounge melody: (bar, beatOffsetInBeats, durationInBeats, midiNote).
    // Plenty of breathing room so it stays atmospheric and never grates.
    private data class Note(val bar: Int, val beat: Double, val dur: Double, val midi: Int)

    private val melody: List<Note> = listOf(
        // Section A: cool call-and-response motif
        Note(0, 1.0, 1.4, 69),   // A4
        Note(0, 2.64, 0.8, 72),  // C5
        Note(0, 3.64, 1.2, 74),  // D5
        Note(1, 1.64, 1.2, 72),  // C5
        Note(1, 3.0, 1.2, 69),   // A4

        Note(2, 1.0, 1.2, 65),   // F4
        Note(2, 2.64, 0.8, 69),  // A4
        Note(2, 3.64, 1.5, 67),  // G4
        Note(3, 2.0, 1.5, 64),   // E4

        Note(4, 0.64, 1.0, 69),  // A4
        Note(4, 2.0, 1.4, 74),   // D5
        Note(5, 0.0, 1.2, 73),   // C#5
        Note(5, 1.64, 1.2, 69),  // A4
        Note(5, 3.0, 1.0, 67),   // G4
        Note(6, 0.0, 2.2, 65),   // F4
        Note(7, 2.64, 1.0, 64),  // E4

        // Section A': warm lift and lazy resolution
        Note(8, 0.64, 1.2, 70),  // Bb4
        Note(8, 2.0, 1.2, 74),   // D5
        Note(8, 3.64, 1.2, 72),  // C5
        Note(9, 1.64, 1.4, 70),  // Bb4
        Note(9, 3.0, 1.2, 69),   // A4

        Note(10, 0.0, 1.8, 72),  // C5
        Note(10, 2.64, 1.0, 69), // A4
        Note(11, 0.0, 1.6, 67),  // G4
        Note(11, 2.0, 1.4, 65),  // F4

        Note(12, 0.64, 1.2, 67), // G4
        Note(12, 2.0, 1.4, 70),  // Bb4
        Note(13, 0.0, 1.2, 69),  // A4
        Note(13, 1.64, 1.4, 67), // G4
        Note(14, 0.0, 2.5, 65),  // F4
        Note(15, 2.64, 1.0, 64), // E4
    )

    fun renderLoop(track: MusicTrack = MusicTrack.LOUNGE): ShortArray = when (track) {
        MusicTrack.LOUNGE -> renderLounge()
        MusicTrack.TECHNO -> renderTechno()
    }

    private fun renderLounge(): ShortArray {
        val buf = FloatArray(LOOP_SAMPLES)

        for (bar in 0 until BARS) {
            val barStart = bar * BAR

            // 1. Walking upright bass on every beat.
            val walk = bassLine[bar]
            for (b in 0 until BEATS_PER_BAR) {
                val start = barStart + b * BEAT
                bassNote(buf, start, (BEAT * 0.92).toInt(), midi(walk[b]), vol = 0.24f)
            }

            // 2. Rhodes electric-piano comping: warm beat 1 + swung syncopated "and-of-2" (or beat 4).
            val chord = chords[bar]
            rhodesChord(buf, barStart, (BEAT * 2.1).toInt(), chord, vol = 0.075f)
            val compStart = barStart + if (bar % 2 == 0) 2 * BEAT + SWING else 3 * BEAT
            rhodesChord(buf, compStart, (BEAT * 1.4).toInt(), chord, vol = 0.055f)

            // 3. Soft brushed ride cymbal: classic jazz swing pattern (1, 2, 2-and, 3, 4, 4-and).
            for (b in 0 until BEATS_PER_BAR) {
                val beatStart = barStart + b * BEAT
                brush(buf, beatStart, ms(55), vol = if (b == 1 || b == 3) 0.045f else 0.030f, seed = bar * 17 + b * 3 + 1)
                if (b == 1 || b == 3) {
                    brush(buf, beatStart + SWING, ms(38), vol = 0.028f, seed = bar * 31 + b * 7 + 5)
                }
            }
        }

        // 4. Mellow late-night lounge lead melody.
        for (n in melody) {
            val start = n.bar * BAR + (n.beat * BEAT).toInt()
            val len = (n.dur * BEAT).toInt()
            leadNote(buf, start, len, midi(n.midi), vol = 0.11f)
        }

        // Gentle master headroom (~26% of full scale) so SFX and table energy shine above it.
        return ShortArray(LOOP_SAMPLES) { i ->
            val s = buf[i].coerceIn(-1f, 1f)
            (s * 32767f * 0.34f).toInt().toShort()
        }
    }

    /**
     * Upbeat AI-arcade chiptune techno loop: 16 bars at 122 BPM (~31.5 s) in
     * A minor with a four-on-the-floor synth kick, crisp 16th hi-hats, pumping
     * octave synth bass, sparkling 16th-note arpeggios, and a playful arcade lead.
     */
    private fun renderTechno(): ShortArray {
        val bpm = 122.0
        val beat = (RATE * 60.0 / bpm).toInt()
        val sixteenth = beat / 4
        val bar = beat * 4
        val total = bar * BARS
        val buf = FloatArray(total)

        // 16-bar upbeat cyber-arcade progression in A minor:
        //   A:  Am | F  | G  | Em | Am | F  | Dm | E7
        //   B:  Am | C  | G  | Dm | F  | G  | Am | E7
        val roots = intArrayOf(
            45, 41, 43, 40, 45, 41, 38, 40,
            45, 48, 43, 38, 41, 43, 45, 40,
        )
        val arpChords: List<IntArray> = listOf(
            intArrayOf(57, 60, 64, 69), // Am
            intArrayOf(53, 57, 60, 65), // F
            intArrayOf(55, 59, 62, 67), // G
            intArrayOf(52, 55, 59, 64), // Em
            intArrayOf(57, 60, 64, 69), // Am
            intArrayOf(53, 57, 60, 65), // F
            intArrayOf(50, 53, 57, 62), // Dm
            intArrayOf(52, 56, 59, 64), // E7

            intArrayOf(57, 60, 64, 69), // Am
            intArrayOf(60, 64, 67, 72), // C
            intArrayOf(55, 59, 62, 67), // G
            intArrayOf(50, 53, 57, 62), // Dm
            intArrayOf(53, 57, 60, 65), // F
            intArrayOf(55, 59, 62, 67), // G
            intArrayOf(57, 60, 64, 69), // Am
            intArrayOf(52, 56, 59, 64), // E7
        )

        for (b in 0 until BARS) {
            val barStart = b * bar
            val root = roots[b]
            val chord = arpChords[b]

            // 1. Four-on-the-floor synth kick + crisp offbeat hi-hats + snare/clap on 2 & 4.
            for (q in 0 until 4) {
                val qStart = barStart + q * beat
                kick(buf, total, qStart, ms(110), vol = 0.28f)
                if (q == 1 || q == 3) {
                    clap(buf, total, qStart, ms(65), vol = 0.09f, seed = b * 19 + q)
                }
                // Crisp 16th-note hi-hats with accent on the offbeat 8th.
                for (s in 0 until 4) {
                    if (s == 0) continue
                    val vol = if (s == 2) 0.055f else 0.025f
                    hihat(buf, total, qStart + s * sixteenth, ms(if (s == 2) 40 else 22), vol, seed = b * 41 + q * 7 + s)
                }
            }

            // 2. Pumping octave synth bass (classic offbeat techno bounce).
            for (step in 0 until 8) {
                val sStart = barStart + step * (beat / 2)
                val pitch = if (step % 2 == 0) root else root + 12
                val vol = if (step % 2 == 1) 0.19f else 0.13f
                acidBass(buf, total, sStart, (beat * 0.44).toInt(), midi(pitch), vol)
            }

            // 3. Sparkling 16th-note chiptune arpeggio.
            val arpOrder = intArrayOf(0, 1, 2, 3, 2, 1, 2, 3, 0, 2, 1, 3, 2, 3, 2, 1)
            for (s in 0 until 16) {
                val n = chord[arpOrder[s]]
                val vol = if (s % 4 == 0) 0.07f else 0.048f
                arpPulse(buf, total, barStart + s * sixteenth, (sixteenth * 0.85).toInt(), midi(n), vol)
            }
        }

        // 4. Playful cyber-arcade synth lead hook (section A + lifted section B).
        val lead: List<Note> = listOf(
            // Section A (bars 0..7)
            Note(0, 0.0, 0.75, 69), Note(0, 1.0, 0.5, 72), Note(0, 1.5, 1.0, 76), Note(0, 3.0, 0.75, 72),
            Note(1, 0.0, 0.75, 74), Note(1, 1.0, 0.5, 72), Note(1, 1.5, 1.5, 69),
            Note(2, 0.0, 0.75, 71), Note(2, 1.0, 0.5, 74), Note(2, 1.5, 1.0, 79), Note(2, 3.0, 0.75, 76),
            Note(3, 0.0, 1.5, 74), Note(3, 2.0, 1.25, 71),
            Note(4, 0.0, 0.75, 69), Note(4, 1.0, 0.5, 72), Note(4, 1.5, 1.0, 76), Note(4, 3.0, 0.75, 79),
            Note(5, 0.0, 1.5, 81), Note(5, 2.0, 1.0, 76),
            Note(6, 0.0, 0.75, 74), Note(6, 1.0, 0.5, 77), Note(6, 1.5, 1.25, 74),
            Note(7, 0.0, 1.25, 76), Note(7, 1.5, 0.5, 74), Note(7, 2.0, 1.5, 71),

            // Section B (bars 8..15): brighter octave lift
            Note(8, 0.0, 0.75, 81), Note(8, 1.0, 0.5, 79), Note(8, 1.5, 1.0, 76), Note(8, 3.0, 0.75, 72),
            Note(9, 0.0, 0.75, 76), Note(9, 1.0, 0.5, 79), Note(9, 1.5, 1.5, 84),
            Note(10, 0.0, 0.75, 83), Note(10, 1.0, 0.5, 79), Note(10, 1.5, 1.25, 74),
            Note(11, 0.0, 1.25, 77), Note(11, 1.5, 0.5, 76), Note(11, 2.0, 1.5, 74),
            Note(12, 0.0, 0.75, 72), Note(12, 1.0, 0.5, 76), Note(12, 1.5, 1.0, 81), Note(12, 3.0, 0.75, 79),
            Note(13, 0.0, 1.0, 79), Note(13, 1.5, 1.0, 76), Note(13, 3.0, 0.75, 74),
            Note(14, 0.0, 1.75, 76), Note(14, 2.0, 1.25, 72),
            Note(15, 0.0, 0.75, 71), Note(15, 1.0, 0.75, 74), Note(15, 2.0, 1.5, 76),
        )
        for (n in lead) {
            val start = n.bar * bar + (n.beat * beat).toInt()
            val len = (n.dur * beat).toInt()
            technoLead(buf, total, start, len, midi(n.midi), vol = 0.095f)
        }

        return ShortArray(total) { i ->
            val s = buf[i].coerceIn(-1f, 1f)
            (s * 32767f * 0.30f).toInt().toShort()
        }
    }

    /** Punchy four-on-the-floor synth kick drum. */
    private fun kick(out: FloatArray, total: Int, start: Int, len: Int, vol: Float) {
        var phase = 0.0
        for (i in 0 until len) {
            val t = i.toFloat() / RATE
            val freq = 42f + 105f * exp(-38f * t)
            phase = (phase + freq / RATE) % 1.0
            val env = min(1f, i.toFloat() / max(1, ms(2))) * exp(-18f * t)
            out[(start + i) % total] += sin(2.0 * PI * phase).toFloat() * vol * env
        }
    }

    /** Tight filtered noise clap/snare on beats 2 & 4. */
    private fun clap(out: FloatArray, total: Int, start: Int, len: Int, vol: Float, seed: Int) {
        val r = Random(seed)
        var prev = 0f
        for (i in 0 until len) {
            val t = i.toFloat() / RATE
            val n = r.nextFloat() * 2f - 1f
            val bp = (n - prev) * 0.65f
            prev = n
            val env = min(1f, i.toFloat() / max(1, ms(2))) * exp(-34f * t)
            out[(start + i) % total] += bp * vol * env
        }
    }

    /** Crisp 16th-note techno hi-hat. */
    private fun hihat(out: FloatArray, total: Int, start: Int, len: Int, vol: Float, seed: Int) {
        val r = Random(seed)
        var prev = 0f
        var prev2 = 0f
        for (i in 0 until len) {
            val t = i.toFloat() / RATE
            val n = r.nextFloat() * 2f - 1f
            val hp1 = (n - prev) * 0.5f
            val hp2 = (hp1 - prev2) * 0.5f
            prev = n
            prev2 = hp1
            val env = min(1f, i.toFloat() / max(1, ms(1))) * exp(-60f * t)
            out[(start + i) % total] += hp2 * vol * env
        }
    }

    /** Pumping low-pass filtered saw/pulse bass. */
    private fun acidBass(out: FloatArray, total: Int, start: Int, len: Int, freq: Float, vol: Float) {
        var phase = 0.0
        var lp = 0f
        val atkS = max(1, ms(3))
        val relS = max(1, ms(18))
        for (i in 0 until len) {
            val t = i.toFloat() / RATE
            phase = (phase + freq / RATE) % 1.0
            val saw = (2.0 * phase - 1.0).toFloat()
            val sub = sin(2.0 * PI * phase).toFloat()
            val cutoff = (0.14f + 0.34f * exp(-14f * t)).coerceIn(0.05f, 0.8f)
            lp += cutoff * (saw - lp)
            val atk = min(1f, i.toFloat() / atkS)
            val rel = if (i > len - relS) (len - i).toFloat() / relS else 1f
            val env = atk * rel * exp(-4.5f * t)
            out[(start + i) % total] += (lp * 0.65f + sub * 0.35f) * vol * env
        }
    }

    /** Sparkling 25%-duty chiptune arpeggio pulse. */
    private fun arpPulse(out: FloatArray, total: Int, start: Int, len: Int, freq: Float, vol: Float) {
        var phase = 0.0
        val atkS = max(1, ms(2))
        val relS = max(1, ms(15))
        for (i in 0 until len) {
            val t = i.toFloat() / RATE
            phase = (phase + freq / RATE) % 1.0
            val pulse = if (phase < 0.25) 1f else -1f
            val atk = min(1f, i.toFloat() / atkS)
            val rel = if (i > len - relS) (len - i).toFloat() / relS else 1f
            val env = atk * rel * exp(-8.5f * t)
            out[(start + i) % total] += pulse * vol * env
        }
    }

    /** Bright, playful retro-techno synth lead with subtle vibrato. */
    private fun technoLead(out: FloatArray, total: Int, start: Int, len: Int, freq: Float, vol: Float) {
        var phase = 0.0
        var lp = 0f
        val atkS = max(1, ms(8))
        val relS = max(1, ms(35))
        for (i in 0 until len) {
            val t = i.toFloat() / RATE
            val vib = min(1f, t / 0.14f) * 0.007f * sin(2.0 * PI * 6.0 * t).toFloat()
            phase = (phase + freq * (1f + vib) / RATE) % 1.0
            val pulse = if (phase < 0.30) 1f else -1f
            val tri = (if (phase < 0.5) phase * 4.0 - 1.0 else 3.0 - phase * 4.0).toFloat()
            val raw = pulse * 0.55f + tri * 0.45f
            lp += 0.32f * (raw - lp)
            val atk = min(1f, i.toFloat() / atkS)
            val rel = if (i > len - relS) (len - i).toFloat() / relS else 1f
            val env = atk * rel * exp(-2.0f * t)
            out[(start + i) % total] += lp * vol * env
        }
    }

    private fun ms(m: Int) = RATE * m / 1000
    private fun midi(n: Int) = (440.0 * 2.0.pow((n - 69) / 12.0)).toFloat()

    /** Warm woody upright bass: fundamental sine + soft low-passed triangle pluck. */
    private fun bassNote(out: FloatArray, start: Int, len: Int, freq: Float, vol: Float) {
        var phase = 0.0
        var lp = 0f
        val attackSamples = max(1, ms(6))
        val releaseSamples = max(1, ms(30))
        for (i in 0 until len) {
            val t = i.toFloat() / RATE
            phase = (phase + freq / RATE) % 1.0
            val tri = (if (phase < 0.5) phase * 4.0 - 1.0 else 3.0 - phase * 4.0).toFloat()
            val sine = sin(2.0 * PI * phase).toFloat()
            val raw = sine * 0.65f + tri * 0.35f
            lp += 0.22f * (raw - lp)
            val atk = min(1f, i.toFloat() / attackSamples)
            val rel = if (i > len - releaseSamples) (len - i).toFloat() / releaseSamples else 1f
            val env = atk * rel * exp(-3.4f * t)
            out[(start + i) % LOOP_SAMPLES] += lp * vol * env
        }
    }

    /** Mellow electric-piano chord with gentle strum, bell-like 2nd harmonic, and warm tremolo. */
    private fun rhodesChord(out: FloatArray, start: Int, len: Int, notes: IntArray, vol: Float) {
        val strumStep = ms(14)
        val attackSamples = max(1, ms(10))
        val releaseSamples = max(1, ms(60))
        notes.forEachIndexed { idx, midiNote ->
            val f = midi(midiNote)
            val noteStart = start + idx * strumStep
            var phase = 0.0
            for (i in 0 until len) {
                val t = i.toFloat() / RATE
                phase = (phase + f / RATE) % 1.0
                val fund = sin(2.0 * PI * phase).toFloat()
                val tine = sin(4.0 * PI * phase).toFloat() * 0.22f * exp(-9.0f * t)
                val trem = 0.88f + 0.12f * sin(2.0 * PI * 4.2 * t).toFloat()
                val atk = min(1f, i.toFloat() / attackSamples)
                val rel = if (i > len - releaseSamples) (len - i).toFloat() / releaseSamples else 1f
                val env = atk * rel * exp(-1.9f * t)
                out[(noteStart + i) % LOOP_SAMPLES] += (fund + tine) * trem * vol * env
            }
        }
    }

    /** Soft brushed jazz ride cymbal using high-pass filtered noise. */
    private fun brush(out: FloatArray, start: Int, len: Int, vol: Float, seed: Int) {
        val r = Random(seed)
        var prev = 0f
        var prev2 = 0f
        for (i in 0 until len) {
            val t = i.toFloat() / RATE
            val n = r.nextFloat() * 2f - 1f
            // Two-stage high-pass for airy, silky cymbal shimmer.
            val hp1 = (n - prev) * 0.5f
            val hp2 = (hp1 - prev2) * 0.5f
            prev = n
            prev2 = hp1
            val env = min(1f, i.toFloat() / max(1, ms(3))) * exp(-36f * t)
            out[(start + i) % LOOP_SAMPLES] += hp2 * vol * env
        }
    }

    /** Mellow lounge lead: sine + gentle triangle warmth with delayed vibrato. */
    private fun leadNote(out: FloatArray, start: Int, len: Int, freq: Float, vol: Float) {
        var phase = 0.0
        val attackSamples = max(1, ms(16))
        val releaseSamples = max(1, ms(70))
        for (i in 0 until len) {
            val t = i.toFloat() / RATE
            val vibDepth = min(1f, t / 0.22f) * 0.008f
            val f = freq * (1f + vibDepth * sin(2.0 * PI * 5.0 * t).toFloat())
            phase = (phase + f / RATE) % 1.0
            val sine = sin(2.0 * PI * phase).toFloat()
            val tri = (if (phase < 0.5) phase * 4.0 - 1.0 else 3.0 - phase * 4.0).toFloat()
            val wave = sine * 0.72f + tri * 0.28f
            val atk = min(1f, i.toFloat() / attackSamples)
            val rel = if (i > len - releaseSamples) (len - i).toFloat() / releaseSamples else 1f
            val env = atk * rel * exp(-1.5f * t)
            out[(start + i) % LOOP_SAMPLES] += wave * vol * env
        }
    }
}
