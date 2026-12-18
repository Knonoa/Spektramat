package com.spektra.latent.integration

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import com.spektra.latent.plugin.ToolResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.UUID

/** Only preview buffers explicitly bound by the active review are available.
 * No capture of UI chrome, chat text, original files or selection dialogs. */
internal class FilinProof(private val left: ImageBitmap, private val right: ImageBitmap,
                          private val leftLabel: String, private val rightLabel: String) {
    val id = UUID.randomUUID().toString()
    fun describe() = obj("id" to id, "left" to leftLabel, "right" to rightLabel)

    suspend fun render(): ToolResult = withContext(Dispatchers.Default) {
        val w = minOf(478, maxOf(left.width, right.width))
        val h = minOf(640, maxOf(left.height, right.height))
        val output = Bitmap.createBitmap(w * 2 + 4, h, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(output)
            canvas.drawColor(Color.rgb(20, 20, 20))
            val paint = Paint(Paint.FILTER_BITMAP_FLAG)
            fun place(image: ImageBitmap, offset: Int) {
                val factor = minOf(1f, w.toFloat() / image.width, h.toFloat() / image.height)
                val width = image.width * factor
                val height = image.height * factor
                val x = offset + (w - width) / 2
                val y = (h - height) / 2
                canvas.drawBitmap(image.asAndroidBitmap(), null, RectF(x, y, x + width, y + height), paint)
            }
            place(left, 0)
            place(right, w + 4)
            val jpeg = ByteArrayOutputStream().use {
                check(output.compress(Bitmap.CompressFormat.JPEG, 90, it))
                it.toByteArray()
            }
            ToolResult.image(jpeg, note = describe().put("preview_only", true).toString())
        } finally { output.recycle() }
    }
}

@Composable
internal fun BindFilinProof(left: ImageBitmap, right: ImageBitmap, leftLabel: String, rightLabel: String) {
    val board = LocalFilinActions.current ?: return
    val proof = remember(left, right, leftLabel, rightLabel) { FilinProof(left, right, leftLabel, rightLabel) }
    DisposableEffect(board, proof) {
        board.proof = proof
        onDispose { if (board.proof === proof) board.proof = null }
    }
}
