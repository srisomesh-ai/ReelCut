package com.srisomesh.reelcut

import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.srisomesh.reelcut.engine.ReelEngine
import com.srisomesh.reelcut.engine.Plan
import com.srisomesh.reelcut.engine.ShotEdits
import com.srisomesh.reelcut.engine.Pace
import com.srisomesh.reelcut.engine.ReelOptions
import com.srisomesh.reelcut.engine.Shape
import com.srisomesh.reelcut.engine.Trans
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Makes real reels on the emulator from the clips in androidTest/assets, with a fast and a slow song.
 * CI pulls files/test-out/ so the videos can be checked frame by frame.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class RenderTest {

    @Test
    fun makesReels() = runBlocking {
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        val assets = inst.context.assets
        val inDir = File(ctx.cacheDir, "test-in").apply { mkdirs() }
        val outDir = File(ctx.filesDir, "test-out").apply { mkdirs(); listFiles()?.filter { it.name.startsWith("reel_") }?.forEach { it.delete() } }
        val names = assets.list("")!!.filter { it.endsWith(".mp4") || it.endsWith(".jpg") || it.endsWith(".mp3") || it.endsWith(".m4a") }
        names.forEach { n -> assets.open(n).use { i -> File(inDir, n).outputStream().use { i.copyTo(it) } } }
        val mediaNames = names.filter { it.endsWith(".mp4") || it.endsWith(".jpg") }.sorted()
        // cam_*.jpg = big phone-camera photos (landscape, portrait, stored sideways with a turn note): only in their own runs
        val media = mediaNames.filter { !it.startsWith("cam_") }.map { Uri.fromFile(File(inDir, it)) }
        val camMedia = mediaNames.filter { it.startsWith("cam_") || it == "clip1.mp4" }.map { Uri.fromFile(File(inDir, it)) }
        val report = StringBuilder()

        data class Run(
            val song: String, val len: Double, val look: String?,
            val opts: ReelOptions = ReelOptions(), val edited: Boolean = false, val cam: Boolean = false,
        )
        val runs = listOf(
            Run("song_fast.mp3", 15.0, null),
            Run("song_slow.m4a", 15.0, null, ReelOptions(title = "Wedding Day")),          // auto speed: slow song -> dissolves
            Run("song_fast.mp3", 10.0, "mono"),
            Run("song_fast.mp3", 15.0, null, edited = true),   // fine-tuned by hand: +1 beat, -1 beat, one shot removed, moment moved
            Run("song_fast.mp3", 15.0, "vhs", ReelOptions(Pace.FAST, title = "DJ Night")),  // TV lines, PLAY stamp, glitch cuts
            Run("song_slow.m4a", 15.0, "vintage", ReelOptions(Pace.SMOOTH, Shape.SQUARE)), // grain, light leak, 1:1
            Run("song_fast.mp3", 15.0, "sunset", ReelOptions(Pace.NORMAL, Shape.WIDE)),    // colour wash, 16:9
            Run("song_long.m4a", 120.0, null, ReelOptions(Pace.SMOOTH, title = "Two Minutes")), // 2-minute reel (23 Nov)
            Run("song_fast.mp3", 15.0, "teal", ReelOptions(Pace.NORMAL), cam = true),   // big camera photos, plain cuts
            Run("song_slow.m4a", 15.0, "teal", ReelOptions(Pace.SMOOTH), cam = true),   // big camera photos, dissolves
            Run("click_vbr.mp3", 15.0, "street", ReelOptions(Pace.FAST)),  // VBR MP3 click track: cuts must land on the clicks
        )
        for ((i, run) in runs.withIndex()) {
            val songName = run.song
            val len = run.len
            val look = run.look
            val t0 = System.currentTimeMillis()
            val session = ReelEngine.prepare(ctx, if (run.cam) camMedia else media, Uri.fromFile(File(inDir, songName)), len) { s, p -> Log.i("RCTEST", "$s $p") }
            val t1 = System.currentTimeMillis()
            val out = File(outDir, "reel_${i + 1}.mp4")
            var plan = ReelEngine.plan(session, 0, look, run.opts)
            if (run.edited) {
                var sh = plan.shots
                sh = ShotEdits.changeLength(sh, plan.grid, 1, 1) ?: error("+1 beat failed")
                sh = ShotEdits.changeLength(sh, plan.grid, 4, -1) ?: error("-1 beat failed")
                sh = ShotEdits.remove(sh, plan.grid, 6) ?: error("remove failed")
                sh = ShotEdits.setMoment(sh, 2, 99.0)   // clamps to the clip end
                plan = Plan(plan.style, sh, plan.grid)
            }
            val lens = plan.shots.map { it.t1 - it.t0 }
            val res = ReelEngine.render(ctx, session, plan, run.opts.shape.pw, run.opts.shape.ph, out, run.opts.title) { _, _ -> }
            val t2 = System.currentTimeMillis()
            val mmr = MediaMetadataRetriever()
            mmr.setDataSource(out.path)
            val durMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0
            // saved upright: real width x height, no "rotate" note (apps that ignore the note showed reels stretched)
            val vw = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toInt() ?: 0
            val vh = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toInt() ?: 0
            val rot = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toInt() ?: 0
            mmr.release()
            val a = session.analysis
            val fades = plan.shots.count { it.trans == Trans.FADE || it.trans == Trans.ZOOM }
            val line = "reel_${i + 1}: song=$songName len=$len look=${res.style.look.name} pace=${res.style.pace} shape=${run.opts.shape.label} " +
                "title=${run.opts.title.ifEmpty { "-" }} dissolves=$fades glitches=${plan.shots.count { it.trans == Trans.GLITCH }} punch=${"%.1f".format(session.analysis.punch)} " +
                "energetic=${res.style.energetic} " +
                "bpm=${"%.1f".format(a.bpm)} beatStrength=${"%.2f".format(a.beatStrength)} brightness=${"%.3f".format(a.brightness)} " +
                "bass=${"%.3f".format(a.bass)} start=${"%.2f".format(a.start)} reelLen=${"%.2f".format(a.len)} " +
                "beats=${a.rel.joinToString(",") { "%.2f".format(it) }} shots=${res.shots} " +
                "shotMin=${"%.2f".format(lens.min())} shotMax=${"%.2f".format(lens.max())} cuts=${plan.shots.joinToString(",") { "%.2f".format(it.t1) }} " +
                "outDurMs=$durMs size=${vw}x$vh rotation=$rot bytes=${out.length()} analyseMs=${t1 - t0} renderMs=${t2 - t1} " +
                "plan=${plan.shots.joinToString(";") { sh -> "%.2f-%.2f:%s:%s@%.2f".format(sh.t0, sh.t1, sh.trans, sh.media?.uri?.lastPathSegment, sh.src0) }}"
            Log.i("RCTEST", line)
            report.appendLine(line)
            assertTrue("reel ${i + 1} too small", out.length() > 50_000)
            assertEquals("reel ${i + 1} saved with a rotate note", 0, rot)
            assertEquals("reel ${i + 1} size", "${run.opts.shape.pw}x${run.opts.shape.ph}", "${vw}x$vh")
            assertTrue("reel ${i + 1} wrong length $durMs", kotlin.math.abs(durMs - a.len * 1000) < 700)
        }
        File(outDir, "report.txt").writeText(report.toString())
    }
}
