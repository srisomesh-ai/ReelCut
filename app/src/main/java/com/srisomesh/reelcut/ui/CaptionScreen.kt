package com.srisomesh.reelcut.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.srisomesh.reelcut.CaptionViewModel
import com.srisomesh.reelcut.CaptionViewModel.Stage
import com.srisomesh.reelcut.engine.CaptionLook
import com.srisomesh.reelcut.engine.CaptionStyle
import com.srisomesh.reelcut.engine.Captions
import com.srisomesh.reelcut.engine.Whisper
import com.srisomesh.reelcut.engine.Word
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** Auto captions screen (owner, 11 Dec 2026): Submagic-style word-by-word captions, the spoken word in orange. */
@OptIn(ExperimentalLayoutApi::class)
@UnstableApi
@Composable
fun CaptionScreen(cvm: CaptionViewModel, onBack: () -> Unit, onSaved: () -> Unit) {
    val stage by cvm.stage.collectAsStateWithLifecycle()
    val video by cvm.video.collectAsStateWithLifecycle()
    val lang by cvm.lang.collectAsStateWithLifecycle()
    val words by cvm.words.collectAsStateWithLifecycle()
    val look by cvm.look.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) cvm.videoPicked(uri) else if (cvm.video.value == null) onBack()
    }
    fun pick() = picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
    // opening the screen goes straight to the video picker
    LaunchedEffect(Unit) { if (stage == Stage.Pick) pick() }
    var editing by remember { mutableStateOf<Int?>(null) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            Text("Auto captions", style = MaterialTheme.typography.titleMedium)
        }

        when (val s = stage) {
            Stage.Pick -> {
                Icon(Icons.Filled.ClosedCaption, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.primary)
                Text("Pick a video with speech. The phone writes the words and lights up each word as it is spoken.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button(onClick = { pick() }, Modifier.fillMaxWidth().height(50.dp), shape = RoundedCornerShape(12.dp)) { Text("Pick video") }
            }

            Stage.Language -> {
                video?.let { CaptionPreview(it, emptyList(), look, Modifier.fillMaxWidth()) }
                Text("Language spoken in the video", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Whisper.languages.forEach { (code, name) ->
                        FilterChip(selected = lang == code, onClick = { cvm.setLang(code) }, label = { Text(name) },
                            shape = RoundedCornerShape(50), colors = chipColors())
                    }
                }
                if (!cvm.hasModel()) {
                    Text("First time only: the speech model (${cvm.model.mb} MB) downloads once. Use Wi-Fi if you can.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { pick() }, Modifier.weight(1f).height(50.dp), shape = RoundedCornerShape(12.dp)) { Text("Other video") }
                    Button(onClick = { cvm.makeCaptions() }, Modifier.weight(1f).height(50.dp), shape = RoundedCornerShape(12.dp)) { Text("Make captions") }
                }
            }

            is Stage.Busy -> {
                Spacer(Modifier.height(40.dp))
                Text(s.label, style = MaterialTheme.typography.bodyMedium)
                LinearProgressIndicator(progress = { s.progress }, modifier = Modifier.fillMaxWidth())
                Text("${(s.progress * 100).roundToInt()}%", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedButton(onClick = { cvm.back() }, shape = RoundedCornerShape(12.dp)) { Text("Cancel") }
            }

            Stage.Edit, is Stage.Exporting -> {
                val exporting = s is Stage.Exporting
                video?.let { CaptionPreview(it, words, look, Modifier.fillMaxWidth()) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CaptionStyle.entries.forEach { st ->
                        FilterChip(selected = look.style == st, onClick = { cvm.setLook(look.copy(style = st)) }, label = { Text(st.label) },
                            shape = RoundedCornerShape(50), colors = chipColors(), enabled = !exporting)
                    }
                }
                LabeledSlider("Size", look.size, 0.7f..1.4f, !exporting) { cvm.setLook(look.copy(size = it)) }
                LabeledSlider("Position", look.posY, 0.15f..0.85f, !exporting) { cvm.setLook(look.copy(posY = it)) }
                Text("Tap a word to fix it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    words.forEachIndexed { i, w ->
                        Text(
                            w.text,
                            Modifier.clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant)
                                .clickable(enabled = !exporting) { editing = i }.padding(horizontal = 10.dp, vertical = 6.dp),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
                if (s is Stage.Exporting) {
                    Text("Exporting… ${(s.progress * 100).roundToInt()}%", style = MaterialTheme.typography.bodySmall)
                    LinearProgressIndicator(progress = { s.progress }, modifier = Modifier.fillMaxWidth())
                } else {
                    Button(onClick = { cvm.export(onSaved) }, Modifier.fillMaxWidth().height(50.dp), shape = RoundedCornerShape(12.dp)) { Text("Export video") }
                }
            }

            is Stage.Done -> {
                CaptionPreview(Uri.fromFile(s.file), emptyList(), look, Modifier.fillMaxWidth())
                Button(onClick = { share(ctx, s.file) }, Modifier.fillMaxWidth().height(50.dp), shape = RoundedCornerShape(12.dp)) {
                    Icon(Icons.Filled.Share, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Share")
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { cvm.back() }, Modifier.weight(1f).height(50.dp), shape = RoundedCornerShape(12.dp)) { Text("Edit again") }
                    OutlinedButton(onClick = { cvm.reset(); pick() }, Modifier.weight(1f).height(50.dp), shape = RoundedCornerShape(12.dp)) { Text("New video") }
                }
            }
        }
    }

    val ei = editing
    val ew = ei?.let { words.getOrNull(it) }
    if (ei != null && ew != null) {
        val i: Int = ei
        var text by remember(i, ew) { mutableStateOf(ew.text) }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text("Fix word") },
            text = { OutlinedTextField(value = text, onValueChange = { text = it.take(30) }, singleLine = true) },
            confirmButton = { TextButton(onClick = { cvm.editWord(i, text); editing = null }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { cvm.editWord(i, ""); editing = null }) { Text("Remove word") } },
        )
    }
}

@Composable
private fun LabeledSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, enabled: Boolean, onChange: (Float) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(64.dp))
        Slider(value = value, onValueChange = onChange, valueRange = range, enabled = enabled, modifier = Modifier.weight(1f))
    }
}

/** The video playing with the captions drawn on top, in the same way as the export ([Captions.draw]). */
@UnstableApi
@Composable
private fun CaptionPreview(uri: Uri, words: List<Word>, look: CaptionLook, modifier: Modifier) {
    val ctx = LocalContext.current
    var ratio by remember(uri) { mutableStateOf(9f / 16f) }
    LaunchedEffect(uri) {
        runCatching { withContext(Dispatchers.IO) { Captions.videoSize(ctx, uri) } }.getOrNull()?.let { (w, h) -> ratio = w.toFloat() / h }
    }
    val player = remember(uri) {
        ExoPlayer.Builder(ctx).build().apply {
            setMediaItem(MediaItem.fromUri(uri))
            repeatMode = Player.REPEAT_MODE_ONE
            prepare()
            playWhenReady = true
        }
    }
    DisposableEffect(player) { onDispose { player.release() } }
    var posMs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(player) { while (true) withFrameNanos { posMs = player.currentPosition } }
    val groups = remember(words, look.style) { Captions.group(words, look.style) }

    Box(modifier.heightIn(max = 460.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.aspectRatio(ratio).clip(RoundedCornerShape(12.dp)).background(Color.Black)) {
            AndroidView(
                factory = { c ->
                    PlayerView(c).apply {
                        useController = true
                        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                        setShutterBackgroundColor(android.graphics.Color.BLACK)
                    }
                },
                update = { it.player = player },
                modifier = Modifier.fillMaxSize(),
            )
            if (groups.isNotEmpty()) {
                Canvas(Modifier.fillMaxSize()) {
                    drawIntoCanvas { Captions.draw(it.nativeCanvas, size.width.toInt(), size.height.toInt(), groups, posMs, look) }
                }
            }
        }
    }
}
