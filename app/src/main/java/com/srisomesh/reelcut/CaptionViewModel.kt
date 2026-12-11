package com.srisomesh.reelcut

import android.app.Application
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.util.UnstableApi
import com.srisomesh.reelcut.engine.CaptionLook
import com.srisomesh.reelcut.engine.Captions
import com.srisomesh.reelcut.engine.Renderer
import com.srisomesh.reelcut.engine.Whisper
import com.srisomesh.reelcut.engine.Word
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Auto captions (owner, 11 Dec 2026): pick a video, pick the language, the phone writes the words, edit, export. */
@UnstableApi
class CaptionViewModel(private val app: Application) : AndroidViewModel(app) {

    sealed interface Stage {
        data object Pick : Stage
        data object Language : Stage
        data class Busy(val label: String, val progress: Float) : Stage
        data object Edit : Stage
        data class Exporting(val progress: Float) : Stage
        data class Done(val file: File) : Stage
    }

    private val prefs = app.getSharedPreferences("reelcut", android.content.Context.MODE_PRIVATE)
    val stage = MutableStateFlow<Stage>(Stage.Pick)
    val video = MutableStateFlow<Uri?>(null)
    val lang = MutableStateFlow(prefs.getString("caption_lang", "en")!!)
    val words = MutableStateFlow<List<Word>>(emptyList())
    val look = MutableStateFlow(CaptionLook())
    val messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    private var job: Job? = null

    val model = Whisper.Model.SMALL
    fun hasModel() = Whisper.hasModel(app, model)

    fun videoPicked(uri: Uri) {
        video.value = uri
        words.value = emptyList()
        stage.value = Stage.Language
    }

    fun setLang(code: String) { lang.value = code; prefs.edit().putString("caption_lang", code).apply() }
    fun setLook(l: CaptionLook) { look.value = l }

    /** Word [i] changed by hand; blank text removes the word. */
    fun editWord(i: Int, text: String) {
        val list = words.value.toMutableList()
        if (i !in list.indices) return
        val t = text.trim()
        if (t.isEmpty()) list.removeAt(i) else list[i] = list[i].copy(text = t)
        words.value = list
    }

    fun makeCaptions() {
        val uri = video.value ?: return
        job?.cancel()
        job = viewModelScope.launch {
            try {
                if (!hasModel()) {
                    stage.value = Stage.Busy("Downloading speech model (${model.mb} MB, first time only)…", 0f)
                    Whisper.download(app, model) { p -> stage.value = Stage.Busy("Downloading speech model (${model.mb} MB, first time only)…", p) }
                }
                stage.value = Stage.Busy("Listening…", 0f)
                val w = Whisper.transcribe(app, uri, lang.value, model) { p -> stage.value = Stage.Busy("Listening…", p) }
                if (w.isEmpty()) {
                    stage.value = Stage.Language
                    messages.tryEmit("No words heard. Check the language and try again.")
                    return@launch
                }
                words.value = w
                stage.value = Stage.Edit
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("ReelCut", "captions failed", e)
                stage.value = Stage.Language
                messages.tryEmit(if (e is IllegalArgumentException && !e.message.isNullOrBlank()) e.message!! else "Could not make captions (${e.javaClass.simpleName})")
            }
        }
    }

    fun export(onSaved: () -> Unit) {
        val uri = video.value ?: return
        job?.cancel()
        job = viewModelScope.launch {
            stage.value = Stage.Exporting(0f)
            try {
                val out = Library.newFile(app)
                val (w, _) = withContext(Dispatchers.IO) { Captions.videoSize(app, uri) }
                Renderer.export(app, { Captions.composition(app, uri, words.value, look.value) }, out, w) { p -> stage.value = Stage.Exporting(p) }
                withContext(Dispatchers.IO) {
                    Library.finish(out, "Captions")
                    Library.saveToGallery(app, out)
                }
                stage.value = Stage.Done(out)
                onSaved()
                messages.tryEmit("Saved to your gallery (Movies/ReelCut)")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("ReelCut", "caption export failed", e)
                stage.value = Stage.Edit
                messages.tryEmit("Could not export (${e.javaClass.simpleName})")
            }
        }
    }

    /** Back inside the captions screen: one step back; returns false when it should leave to Home. */
    fun back(): Boolean {
        when (stage.value) {
            Stage.Pick -> return false
            Stage.Language -> { reset(); return false }
            is Stage.Busy -> { job?.cancel(); stage.value = Stage.Language }
            Stage.Edit -> stage.value = Stage.Language
            is Stage.Exporting -> { job?.cancel(); stage.value = Stage.Edit }
            is Stage.Done -> stage.value = Stage.Edit
        }
        return true
    }

    fun reset() {
        job?.cancel()
        video.value = null
        words.value = emptyList()
        stage.value = Stage.Pick
    }
}
