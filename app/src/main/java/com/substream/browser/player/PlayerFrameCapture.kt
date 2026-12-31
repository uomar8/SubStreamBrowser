package com.substream.browser.player

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.view.TextureView
import java.io.File
import java.io.FileOutputStream

/**
 * Captures the current video frame from ExoPlayer's TextureView into Pictures/SubStream/.
 */
object PlayerFrameCapture {

    fun findTextureView(root: android.view.View?): TextureView? {
        if (root is TextureView) return root
        if (root is android.view.ViewGroup) {
            for (i in 0 until root.childCount) {
                findTextureView(root.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    fun captureToPictures(context: Context, textureView: TextureView?, titleHint: String): Result<String> = runCatching {
        val tv = textureView ?: error("Video surface not ready")
        val bmp = tv.bitmap ?: error("Frame unavailable")
        val safeName = titleHint.replace(Regex("[^A-Za-z0-9._-]"), "_").take(32).ifBlank { "SubStream" }
        val fileName = "${safeName}_${System.currentTimeMillis()}.png"
        val resolver = context.applicationContext.contentResolver
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/SubStream")
            }
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: error("Could not create screenshot entry")
            resolver.openOutputStream(uri)?.use { out ->
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        } else {
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "SubStream").apply { mkdirs() }
            FileOutputStream(File(dir, fileName)).use { out ->
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        }
        "Pictures/SubStream/$fileName"
    }
}
