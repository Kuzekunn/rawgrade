package app.rawgrade

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import androidx.exifinterface.media.ExifInterface
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

val RAW_EXT = setOf("arw", "dng", "srf", "sr2")

fun isRaw(name: String?) = name?.substringAfterLast('.', "")?.lowercase() in RAW_EXT

data class RawItem(val uri: Uri, val name: String, val modified: Long)

/** Lists raw files in the chosen tree, one level of subfolders deep (DCIM/100MSDCF style). */
fun listRaws(ctx: Context, tree: Uri): List<RawItem> {
    val root = DocumentFile.fromTreeUri(ctx, tree) ?: return emptyList()
    val out = ArrayList<RawItem>()
    fun scan(dir: DocumentFile, depth: Int) {
        for (f in dir.listFiles()) {
            if (f.isDirectory && depth < 2) scan(f, depth + 1)
            else if (f.isFile && isRaw(f.name)) out += RawItem(f.uri, f.name ?: "?", f.lastModified())
        }
    }
    scan(root, 0)
    return out.sortedByDescending { it.modified }
}

fun displayName(ctx: Context, uri: Uri): String =
    ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    } ?: uri.lastPathSegment?.substringAfterLast('/') ?: "image"

fun loadThumb(ctx: Context, uri: Uri, target: Int = 384): Bitmap? = runCatching {
    val bytes = ctx.contentResolver.openFileDescriptor(uri, "r")?.use { Native.thumb(it.fd) } ?: return null
    val flip = bytes[3].toInt()
    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 4, bytes.size - 4, o)
    var s = 1
    while (o.outWidth / (s * 2) >= target && o.outHeight / (s * 2) >= target) s *= 2
    val bmp = BitmapFactory.decodeByteArray(bytes, 4, bytes.size - 4, BitmapFactory.Options().apply { inSampleSize = s })
        ?: return null
    val deg = when (flip) { 3 -> 180f; 5 -> 270f; 6 -> 90f; else -> 0f }
    if (deg == 0f) bmp else Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(deg) }, true)
}.getOrNull()

// ---- recipes: persisted per source file so reopening restores the edit ----

fun recipeJson(p: FloatArray): JSONObject = JSONObject().apply {
    put("version", 1)
    val a = JSONObject()
    for (s in SLIDERS) a.put(s.label.lowercase(), p[s.index].toDouble())
    put("adjustments", a)
}

fun saveRecipe(ctx: Context, src: Uri, p: FloatArray) {
    ctx.getSharedPreferences("recipes", 0).edit().putString(src.toString(), recipeJson(p).toString()).apply()
}

fun loadRecipe(ctx: Context, src: Uri, into: FloatArray): Boolean {
    val s = ctx.getSharedPreferences("recipes", 0).getString(src.toString(), null) ?: return false
    val a = runCatching { JSONObject(s).getJSONObject("adjustments") }.getOrNull() ?: return false
    for (d in SLIDERS) into[d.index] = a.optDouble(d.label.lowercase(), 0.0).toFloat()
    return true
}

// ---- presets: name -> adjustments (same keys as the recipe sidecar) ----

fun loadPresets(ctx: Context): Map<String, FloatArray> {
    val all = ctx.getSharedPreferences("presets", 0).all
    return all.entries.mapNotNull { (name, v) ->
        val a = runCatching { JSONObject(v as String).getJSONObject("adjustments") }.getOrNull() ?: return@mapNotNull null
        val arr = FloatArray(P.COUNT)
        for (sd in SLIDERS) arr[sd.index] = a.optDouble(sd.label.lowercase(), 0.0).toFloat()
        name to arr
    }.sortedBy { it.first.lowercase() }.toMap()
}

fun savePreset(ctx: Context, name: String, p: FloatArray) {
    ctx.getSharedPreferences("presets", 0).edit().putString(name, recipeJson(p).toString()).apply()
}

fun deletePreset(ctx: Context, name: String) {
    ctx.getSharedPreferences("presets", 0).edit().remove(name).apply()
}

// ---- export ----

/** Full-res decode + CPU grade (same maths as the shader), JPEG into Pictures/RawGrade, JSON sidecar into Documents/RawGrade. */
fun exportJpeg(ctx: Context, handle: Long, src: Uri, params: FloatArray, metaJson: String): String {
    val base = displayName(ctx, src).substringBeforeLast('.')
    val fh = Native.decodeFull(handle)
    val bmp: Bitmap
    try {
        val (w, h) = Native.fullSize(fh).let { it[0] to it[1] }
        bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Native.renderFull(fh, params, bmp)
    } finally {
        Native.freeFull(fh)
    }
    val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
    val name = "${base}_rg_$stamp"
    val cr = ctx.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, "$name.jpg")
        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
        put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/RawGrade")
        put(MediaStore.Images.Media.IS_PENDING, 1)
    }
    val out = cr.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
        ?: throw IllegalStateException("MediaStore insert failed")
    try {
        cr.openOutputStream(out)!!.use { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        bmp.recycle()
        runCatching { writeExif(ctx, out, metaJson) }
        values.clear(); values.put(MediaStore.Images.Media.IS_PENDING, 0)
        cr.update(out, values, null, null)
    } catch (e: Exception) {
        cr.delete(out, null, null); throw e
    }
    // sidecar
    runCatching {
        val side = recipeJson(params).apply {
            put("source", displayName(ctx, src))
            put("output", "$name.jpg")
            put("camera", JSONObject(metaJson))
            put("app", "RawGrade " + BuildConfigShim.version(ctx))
        }
        val sv = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "$name.json")
            put(MediaStore.MediaColumns.MIME_TYPE, "application/json")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Documents/RawGrade")
        }
        cr.insert(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), sv)?.let { u ->
            cr.openOutputStream(u)!!.use { it.write(side.toString(2).toByteArray()) }
        }
    }
    return "Pictures/RawGrade/$name.jpg"
}

private fun writeExif(ctx: Context, uri: Uri, metaJson: String) {
    val m = JSONObject(metaJson)
    ctx.contentResolver.openFileDescriptor(uri, "rw")!!.use { pfd ->
        val ex = ExifInterface(pfd.fileDescriptor)
        ex.setAttribute(ExifInterface.TAG_MAKE, m.optString("make"))
        ex.setAttribute(ExifInterface.TAG_MODEL, m.optString("model"))
        m.optString("lens").takeIf { it.isNotBlank() }?.let { ex.setAttribute(ExifInterface.TAG_LENS_MODEL, it) }
        m.optDouble("iso").takeIf { it > 0 }?.let { ex.setAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, it.toInt().toString()) }
        m.optDouble("shutter").takeIf { it > 0 }?.let { ex.setAttribute(ExifInterface.TAG_EXPOSURE_TIME, it.toString()) }
        m.optDouble("aperture").takeIf { it > 0 }?.let { ex.setAttribute(ExifInterface.TAG_F_NUMBER, it.toString()) }
        m.optDouble("focal").takeIf { it > 0 }?.let { ex.setAttribute(ExifInterface.TAG_FOCAL_LENGTH, "${(it * 10).toInt()}/10") }
        m.optLong("timestamp").takeIf { it > 0 }?.let {
            ex.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(Date(it * 1000)))
        }
        ex.setAttribute(ExifInterface.TAG_SOFTWARE, "RawGrade")
        ex.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
        ex.saveAttributes()
    }
}

object BuildConfigShim {
    fun version(ctx: Context): String = runCatching {
        if (Build.VERSION.SDK_INT >= 33)
            ctx.packageManager.getPackageInfo(ctx.packageName, android.content.pm.PackageManager.PackageInfoFlags.of(0)).versionName
        else @Suppress("DEPRECATION") ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName
    }.getOrNull() ?: "?"
}
