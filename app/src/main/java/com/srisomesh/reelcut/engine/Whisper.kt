package com.srisomesh.reelcut.engine

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

/**
 * Auto captions (owner, 11 Dec 2026): speech -> words with times, on the phone with whisper.cpp.
 * Free, no server. English, Telugu and Hindi. The model is downloaded once (first use) and kept in the app.
 */
object Whisper {

    /** Speech models. SMALL is what the app uses (Telugu needs at least "small"); BASE only for the emulator test. */
    enum class Model(val file: String, val mb: Int) {
        SMALL("ggml-small-q5_1.bin", 182),
        BASE("ggml-base-q5_1.bin", 57);
        val url get() = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/$file"
    }

    /** Languages offered (code, name). */
    val languages = listOf("en" to "English", "te" to "Telugu", "hi" to "Hindi")

    private val loaded by lazy { System.loadLibrary("reelcut_whisper"); true }

    fun modelFile(ctx: Context, m: Model) = File(File(ctx.filesDir, "models").apply { mkdirs() }, m.file)
    fun hasModel(ctx: Context, m: Model) = modelFile(ctx, m).let { it.exists() && it.length() > m.mb * 900_000L }

    /** Downloads the model once; a stopped download carries on from where it stopped. */
    suspend fun download(ctx: Context, m: Model, onProgress: (Float) -> Unit) = withContext(Dispatchers.IO) {
        if (hasModel(ctx, m)) return@withContext
        val dest = modelFile(ctx, m)
        val part = File(dest.path + ".part")
        val client = OkHttpClient.Builder().readTimeout(60, TimeUnit.SECONDS).followRedirects(true).build()
        val have = if (part.exists()) part.length() else 0L
        val req = Request.Builder().url(m.url).apply { if (have > 0) header("Range", "bytes=$have-") }.build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalArgumentException("Could not download the speech model (${resp.code}). Check the internet and try again.")
            val append = have > 0 && resp.code == 206
            val body = resp.body ?: throw IllegalArgumentException("Could not download the speech model")
            val total = (if (append) have else 0L) + body.contentLength()
            var done = if (append) have else 0L
            FileOutputStream(part, append).use { out ->
                body.byteStream().use { inp ->
                    val buf = ByteArray(1 shl 16)
                    var last = 0L
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = inp.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (total > 0 && done - last > 500_000) { last = done; onProgress(done.toFloat() / total) }
                    }
                }
            }
        }
        if (!part.renameTo(dest)) throw IllegalStateException("Could not save the speech model")
        onProgress(1f)
    }

    /**
     * Listens to the sound of [uri] and returns its words with times. [lang] = "en" / "te" / "hi".
     * Cancelling the coroutine stops the native work, then returns.
     */
    suspend fun transcribe(ctx: Context, uri: Uri, lang: String, m: Model, onProgress: (Float) -> Unit): List<Word> {
        check(loaded)
        val samples = withContext(Dispatchers.IO) { AudioDecoder.decodeMono(ctx, uri, 16_000, 20 * 60.0) }
        if (samples.size < 16_000 / 2) throw IllegalArgumentException("This video has no sound to caption")
        val handle = withContext(Dispatchers.IO) { nInit(modelFile(ctx, m).absolutePath) }
        if (handle == 0L) { modelFile(ctx, m).delete(); throw IllegalArgumentException("The speech model was damaged. Tap again to download it.") }
        try {
            val words = coroutineScope {
                var finished = false
                val poll = launch {
                    try {
                        while (true) { delay(300); onProgress(nProgress() / 100f) }
                    } finally {
                        if (!finished) nCancel()   // leaving the screen stops the listening
                    }
                }
                // runs to the end even when cancelled (nCancel makes it stop early), so the model is never freed while in use
                val n = withContext(NonCancellable + Dispatchers.Default) {
                    nRun(handle, samples, lang, Runtime.getRuntime().availableProcessors().coerceIn(2, 4))
                }
                finished = true
                poll.cancel()
                coroutineContext.ensureActive()
                if (n < 0) throw IllegalStateException("Speech-to-text failed")
                List(n) { i -> Triple(String(nText(handle, i), Charsets.UTF_8), nT0(handle, i) * 10, nT1(handle, i) * 10) }
            }
            onProgress(1f)
            return cleanWords(words)
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { nFree(handle) }
        }
    }

    /** Drops "[Music]"-type notes and empty bits, puts lone punctuation on the word before, keeps times in order. */
    internal fun cleanWords(raw: List<Triple<String, Long, Long>>): List<Word> {
        val out = ArrayList<Word>()
        for ((t, a, b) in raw) {
            val s = t.trim()
            if (s.isEmpty()) continue
            if (Regex("""^[\[(*♪].*[\])*♪]$""").matches(s)) continue   // [Music], (laughs), *applause*, ♪
            if (s.all { !it.isLetterOrDigit() }) {
                if (out.isNotEmpty()) out[out.size - 1] = out.last().copy(text = out.last().text + s)
                continue
            }
            val start = maxOf(a, out.lastOrNull()?.startMs ?: 0L)
            out.add(Word(s, start, maxOf(b, start + 80)))
        }
        return out
    }

    @JvmStatic private external fun nInit(path: String): Long
    @JvmStatic private external fun nFree(h: Long)
    @JvmStatic private external fun nRun(h: Long, samples: FloatArray, lang: String, threads: Int): Int
    @JvmStatic private external fun nProgress(): Int
    @JvmStatic private external fun nCancel()
    @JvmStatic private external fun nText(h: Long, i: Int): ByteArray
    @JvmStatic private external fun nT0(h: Long, i: Int): Long
    @JvmStatic private external fun nT1(h: Long, i: Int): Long
}
