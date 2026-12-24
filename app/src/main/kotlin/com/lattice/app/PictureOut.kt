package com.lattice.app

import android.app.WallpaperManager
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What leaves the app with a picture: into the gallery, to another app, onto the wallpaper. */
object PictureOut {
    private const val TAG = "PictureOut"
    private val FOLDER = Environment.DIRECTORY_PICTURES + "/Lattice"

    enum class Saved { New, Already, Failed }

    /** The original file into the gallery, `Pictures/Lattice`. No permission: an app may add its own. */
    suspend fun download(ctx: Context, o: Pictures.Original.Ready): Saved = withContext(Dispatchers.IO) {
        val cr = ctx.contentResolver
        val table = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        var uri: android.net.Uri? = null
        try {
            // The same picture, saved before and still there: say so rather than add "(1)".
            cr.query(
                table, arrayOf(MediaStore.Images.Media._ID),
                "${MediaStore.Images.Media.RELATIVE_PATH}=? AND ${MediaStore.Images.Media.DISPLAY_NAME}=? AND ${MediaStore.Images.Media.SIZE}=?",
                arrayOf("$FOLDER/", o.file.name, o.file.length().toString()), null,
            )?.use { if (it.moveToFirst()) return@withContext Saved.Already }
            uri = cr.insert(table, ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, o.file.name)
                put(MediaStore.Images.Media.MIME_TYPE, o.mime)
                put(MediaStore.Images.Media.RELATIVE_PATH, FOLDER)
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }) ?: error("no row")
            cr.openOutputStream(uri)!!.use { out -> o.file.inputStream().use { it.copyTo(out) } }
            cr.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            Log.i(TAG, "saved ${o.file.name}, ${o.file.length()} bytes")
            Saved.New
        } catch (e: Exception) {
            Log.w(TAG, "download: $e")
            uri?.let { runCatching { cr.delete(it, null, null) } }
            Saved.Failed
        }
    }

    /** Android's share sheet with the original file. False when nothing could take it. */
    fun share(ctx: Context, o: Pictures.Original.Ready): Boolean = runCatching {
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".pictures", o.file)
        val send = Intent(Intent.ACTION_SEND).setType(o.mime).putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(null, uri)
        ctx.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }.onFailure { Log.w(TAG, "share: $it") }.isSuccess

    fun shareText(ctx: Context, text: String) {
        runCatching { ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null)) }
            .onFailure { Log.w(TAG, "share text: $it") }
    }

    /** False on a phone whose owner or maker does not let apps set one. */
    fun canSetWallpaper(ctx: Context): Boolean = WallpaperManager.getInstance(ctx).let { it.isWallpaperSupported && it.isSetWallpaperAllowed }

    enum class Where(val flags: Int) {
        Home(WallpaperManager.FLAG_SYSTEM), Lock(WallpaperManager.FLAG_LOCK),
        Both(WallpaperManager.FLAG_SYSTEM or WallpaperManager.FLAG_LOCK),
    }

    /** The part of [pic] in [crop], at [w] × [h] pixels (the screen), as the wallpaper. */
    suspend fun wallpaper(ctx: Context, pic: Bitmap, crop: PictureMath.Crop, w: Int, h: Int, where: Where): Boolean =
        withContext(Dispatchers.IO) {
            try {
                val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                Canvas(out).apply {
                    drawColor(android.graphics.Color.BLACK)   // under a see-through picture
                    drawBitmap(pic, Rect(crop.left, crop.top, crop.right, crop.bottom), Rect(0, 0, w, h), Paint(Paint.FILTER_BITMAP_FLAG))
                }
                val id = WallpaperManager.getInstance(ctx).setBitmap(out, null, true, where.flags)
                Log.i(TAG, "wallpaper $where: $id")
                id != 0
            } catch (e: Exception) { Log.w(TAG, "wallpaper: $e"); false } catch (e: OutOfMemoryError) { Log.w(TAG, "wallpaper: $e"); false }
        }
}
