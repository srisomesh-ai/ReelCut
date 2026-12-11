package com.srisomesh.reelcut.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** One spoken word and when it is said (ms from the start of the video). */
data class Word(val text: String, val startMs: Long, val endMs: Long)

/** Caption styles approved by the owner (11 Dec 2026): "Orange pop" and "Stacked". */
enum class CaptionStyle(val label: String) { ORANGE_POP("Orange pop"), STACKED("Stacked") }

/** [size] 0.7-1.4 (1 = normal), [posY] where the caption's middle sits, 0 = top, 1 = bottom. */
data class CaptionLook(val style: CaptionStyle = CaptionStyle.ORANGE_POP, val size: Float = 1f, val posY: Float = 0.7f)

/** Words shown together on screen. */
class CaptionGroup(val words: List<Word>, val showMs: Long, val hideMs: Long)

object Captions {

    const val ORANGE = 0xFFFFA500.toInt()

    /**
     * Splits the words into small groups: up to 3 words (Orange pop: at most ~16 letters), a new group after a pause
     * or at the end of a sentence. A group stays on screen until the next one starts, unless there is a long pause.
     */
    fun group(words: List<Word>, style: CaptionStyle): List<CaptionGroup> {
        val raw = ArrayList<MutableList<Word>>()
        var cur = ArrayList<Word>()
        for (w in words) {
            val prev = cur.lastOrNull()
            val letters = cur.sumOf { it.text.length } + w.text.length
            val breakHere = prev != null && (
                cur.size >= 3 ||
                    (style == CaptionStyle.ORANGE_POP && letters > 16) ||
                    w.startMs - prev.endMs > 600 ||
                    prev.text.last() in ".?!,।")
            if (breakHere) { raw.add(cur); cur = ArrayList() }
            cur.add(w)
        }
        if (cur.isNotEmpty()) raw.add(cur)
        return raw.mapIndexed { i, g ->
            val next = raw.getOrNull(i + 1)?.first()?.startMs
            val end = g.last().endMs
            val hide = if (next != null && next - end < 700) next else end + 400
            CaptionGroup(g, g.first().startMs, max(hide, g.first().startMs + 300))
        }
    }

    /** Draws the caption for time [tMs] onto a canvas of [w] x [h] (same code for the preview and the export). */
    fun draw(cv: Canvas, w: Int, h: Int, groups: List<CaptionGroup>, tMs: Long, look: CaptionLook) {
        val g = groups.firstOrNull { tMs >= it.showMs && tMs < it.hideMs } ?: return
        val active = g.words.indexOfLast { tMs >= it.startMs }.coerceAtLeast(0)
        val u = min(w, h) / 720f * look.size
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val stroke = Paint(paint).apply {
            style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND; color = Color.BLACK
        }
        // the spoken word grows a little as it is said ("pop"), over 90 ms
        val popT = ((tMs - g.words[active].startMs) / 90f).coerceIn(0f, 1f)
        val pop = 1f + 0.18f * popT
        val cy = h * look.posY

        when (look.style) {
            CaptionStyle.ORANGE_POP -> {
                // one line, CAPITALS, words appear as they are said; the spoken one orange and bigger
                val base = 64f * u
                val texts = g.words.map { it.text.uppercase() }
                fun widthAt(fs: Float) = run {
                    paint.textSize = fs
                    texts.sumOf { paint.measureText(it).toDouble() }.toFloat() + (paint.measureText(" ") + fs * 0.22f) * (texts.size - 1)
                }
                var fs = base
                while (widthAt(fs * 1.18f) > w * 0.9f && fs > 20f) fs -= 2f
                paint.textSize = fs
                // extra room so the growing spoken word never touches its neighbours
                val space = paint.measureText(" ") + fs * 0.22f
                val widths = texts.map { paint.measureText(it) }
                var x = (w - (widths.sum() + space * (texts.size - 1))) / 2f
                val y = cy - (paint.descent() + paint.ascent()) / 2
                for (i in texts.indices) {
                    val mid = x + widths[i] / 2
                    if (i <= active) {
                        val s = if (i == active) pop else 1f
                        paint.textSize = fs * s; stroke.textSize = fs * s
                        stroke.strokeWidth = fs * s * 0.16f
                        cv.drawText(texts[i], mid, y, stroke)
                        paint.color = if (i == active) ORANGE else Color.WHITE
                        cv.drawText(texts[i], mid, y, paint)
                    }
                    x += widths[i] + space
                }
            }
            CaptionStyle.STACKED -> {
                // one word per row, all words of the group shown; the spoken one orange and bigger
                var fs = 70f * u
                paint.textSize = fs
                val widest = g.words.maxOf { paint.measureText(it.text) } * 1.18f
                if (widest > w * 0.9f) fs *= w * 0.9f / widest
                val row = fs * 1.25f
                val top = cy - row * (g.words.size - 1) / 2f
                for ((i, wd) in g.words.withIndex()) {
                    val s = if (i == active) pop else 1f
                    paint.textSize = fs * s; stroke.textSize = fs * s
                    stroke.strokeWidth = fs * s * 0.16f
                    val y = top + row * i - (paint.descent() + paint.ascent()) / 2
                    cv.drawText(wd.text, w / 2f, y, stroke)
                    paint.color = if (i == active && tMs >= wd.startMs) ORANGE else Color.WHITE
                    cv.drawText(wd.text, w / 2f, y, paint)
                }
            }
        }
    }

    /** Size the video is shown at (turn note applied), made even and at most 1920 on the long side. */
    fun videoSize(ctx: Context, uri: Uri): Pair<Int, Int> {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(ctx, uri)
            var w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 1080
            var h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 1920
            val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            if (rot == 90 || rot == 270) { val t = w; w = h; h = t }
            val k = min(1f, 1920f / max(w, h))
            fun even(v: Float) = (v / 2f).roundToInt() * 2
            return even(w * k) to even(h * k)
        } finally {
            r.release()
        }
    }

    /** The whole video with its own sound, captions burned in. */
    @UnstableApi
    fun composition(ctx: Context, uri: Uri, words: List<Word>, look: CaptionLook): Composition {
        val (w, h) = videoSize(ctx, uri)
        val groups = group(words, look.style)
        val overlay = object : BitmapOverlay() {
            // two pictures in turn: Media3 only re-uploads when a different Bitmap object comes back
            private val bufs = arrayOf(Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888), Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888))
            private var which = 0
            private var first = Long.MIN_VALUE
            private var lastKey = ""
            override fun getBitmap(presentationTimeUs: Long): Bitmap {
                if (first == Long.MIN_VALUE) first = presentationTimeUs
                val t = (presentationTimeUs - first) / 1000
                val gi = groups.indexOfFirst { t >= it.showMs && t < it.hideMs }
                val g = groups.getOrNull(gi)
                val wi = g?.words?.indexOfLast { t >= it.startMs } ?: -1
                val popping = g != null && wi >= 0 && t - g.words[wi].startMs < 100
                val key = if (popping) "$gi/$wi/$t" else "$gi/$wi"
                if (key != lastKey) {
                    lastKey = key
                    which = 1 - which
                    val b = bufs[which]
                    b.eraseColor(Color.TRANSPARENT)
                    draw(Canvas(b), w, h, groups, t, look)
                }
                return bufs[which]
            }
        }
        val effects = Effects(
            emptyList<AudioProcessor>(),
            listOf<Effect>(Presentation.createForWidthAndHeight(w, h, Presentation.LAYOUT_SCALE_TO_FIT), OverlayEffect(listOf(overlay))),
        )
        val item = EditedMediaItem.Builder(MediaItem.fromUri(uri)).setEffects(effects).build()
        return Composition.Builder(listOf(EditedMediaItemSequence(listOf(item)))).build()
    }
}
