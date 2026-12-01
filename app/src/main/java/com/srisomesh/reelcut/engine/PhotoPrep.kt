package com.srisomesh.reelcut.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max

/**
 * Photos cropped to the exact reel size before rendering (owner, 1 Dec: photos looked stretched every few seconds).
 * Media3 mixed up the sizes of photos of different shapes that follow each other (and the black filler of the
 * dissolve layer), so a photo was squeezed into the wrong shape. With every picture already the reel's size and
 * shape there is nothing left to mix up. The phone's "turn" note (EXIF) is applied by ImageDecoder.
 */
object PhotoPrep {

    /** The photo as a width x height JPEG (cover: centred, cropped), cached by photo + size. */
    suspend fun prepare(context: Context, uri: Uri, width: Int, height: Int): Uri = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "rc_photos").apply { mkdirs() }
        val f = File(dir, "${uri.toString().hashCode().toUInt()}_${width}x$height.jpg")
        if (f.length() > 0) return@withContext Uri.fromFile(f)
        val src = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { dec, info, _ ->
            dec.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            // shrink big camera photos while decoding, never below the reel size
            val s = minOf(info.size.width, info.size.height) / max(1, minOf(width, height))
            dec.setTargetSampleSize(Integer.highestOneBit(s.coerceAtLeast(1)))
        }
        val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val scale = max(width.toFloat() / src.width, height.toFloat() / src.height)
        val cw = (width / scale).toInt().coerceAtMost(src.width)
        val ch = (height / scale).toInt().coerceAtMost(src.height)
        val left = (src.width - cw) / 2
        val top = (src.height - ch) / 2
        Canvas(out).drawBitmap(src, Rect(left, top, left + cw, top + ch), Rect(0, 0, width, height), Paint(Paint.FILTER_BITMAP_FLAG))
        src.recycle()
        val tmp = File(dir, f.name + ".tmp")
        tmp.outputStream().use { out.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        out.recycle()
        tmp.renameTo(f)
        Uri.fromFile(f)
    }

    /** A black picture of the reel's size (the never-seen parts of the dissolve layer). */
    fun black(context: Context, width: Int, height: Int): File {
        val f = File(context.cacheDir, "rc_black_${width}x$height.png")
        if (f.length() == 0L) {
            val b = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            b.eraseColor(android.graphics.Color.BLACK)
            f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
            b.recycle()
        }
        return f
    }
}
