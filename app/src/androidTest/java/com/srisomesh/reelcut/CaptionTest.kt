package com.srisomesh.reelcut

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.srisomesh.reelcut.engine.CaptionLook
import com.srisomesh.reelcut.engine.CaptionStyle
import com.srisomesh.reelcut.engine.Captions
import com.srisomesh.reelcut.engine.Renderer
import com.srisomesh.reelcut.engine.Whisper
import com.srisomesh.reelcut.engine.Word
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Auto captions on the emulator: burns captions into a short talking video (captions/speech_clip.mp4,
 * "Bharat GPS Tracker. Track your vehicle live on your phone. Call us today.").
 * CI pulls files/test-out/captions_* so the frames can be checked.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class CaptionTest {

    private fun input(): Uri {
        val inst = InstrumentationRegistry.getInstrumentation()
        val f = File(inst.targetContext.cacheDir, "speech_clip.mp4")
        inst.context.assets.open("captions/speech_clip.mp4").use { i -> f.outputStream().use { i.copyTo(it) } }
        return Uri.fromFile(f)
    }

    private fun outDir() = File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir, "test-out").apply { mkdirs() }

    /** Fixed words (no speech model): checks the drawing and the export. */
    @Test
    fun burnsFixedCaptions() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val words = "Bharat GPS Tracker. Track your vehicle live on your phone. Call us today.".split(" ")
            .mapIndexed { i, t -> Word(t, 300L + i * 480, 300L + i * 480 + 420) }
        val out = File(outDir(), "captions_fixed.mp4")
        Renderer.export(ctx, { Captions.composition(ctx, input(), words, CaptionLook(CaptionStyle.ORANGE_POP)) }, out, 540) {}
        assertTrue("caption video made", out.length() > 50_000)
    }

    /** The real thing: downloads the small test model, listens, then burns the words in (Stacked style). */
    @Test
    fun hearsAndBurnsCaptions() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val m = Whisper.Model.BASE
        Whisper.download(ctx, m) {}
        val uri = input()
        val t0 = System.currentTimeMillis()
        val words = Whisper.transcribe(ctx, uri, "en", m) {}
        val ms = System.currentTimeMillis() - t0
        File(outDir(), "captions_words.txt").writeText(
            "==WORDS ${words.size} in $ms ms: " + words.joinToString(" ") { "${it.text}[${it.startMs}-${it.endMs}]" } + "\n"
        )
        val all = words.joinToString(" ") { it.text.lowercase() }
        assertTrue("heard the words: $all", words.size >= 8 && "vehicle" in all && "phone" in all)
        val out = File(outDir(), "captions_auto.mp4")
        Renderer.export(ctx, { Captions.composition(ctx, uri, words, CaptionLook(CaptionStyle.STACKED)) }, out, 540) {}
        assertTrue("caption video made", out.length() > 50_000)
    }
}
