package com.mustafa.cartoonify

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class MainActivity : Activity() {
    private lateinit var preview: ImageView
    private lateinit var status: TextView
    private lateinit var endpoint: EditText
    private lateinit var progress: ProgressBar
    private val worker: ExecutorService = Executors.newSingleThreadExecutor()
    private val prefs by lazy { getSharedPreferences("cartoonify", MODE_PRIVATE) }

    private var original: Bitmap? = null
    private var edited: Bitmap? = null
    private var showingOriginal = false
    private var busy = false
    private var cameraUri: Uri? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        endpoint.setText(prefs.getString("endpoint", "") ?: "")
    }

    override fun onPause() {
        super.onPause()
        prefs.edit().putString("endpoint", endpoint.text.toString().trim()).apply()
    }

    override fun onDestroy() {
        super.onDestroy()
        worker.shutdownNow()
    }

    // ---------------------------------------------------------------- UI

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun buildUi() {
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(24))
            setBackgroundColor(Color.rgb(12, 17, 31))
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        page.addView(TextView(this).apply {
            text = "CARTOONIFY  ✦"
            textSize = 26f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(8), dp(12), dp(8), dp(4))
        })
        page.addView(TextView(this).apply {
            text = "حوّل صورك إلى عالم كرتوني"
            textSize = 15f; gravity = Gravity.CENTER; setTextColor(Color.LTGRAY)
            setPadding(dp(8), 0, dp(8), dp(12))
        })
        preview = ImageView(this).apply {
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(Color.rgb(27, 35, 54))
            setImageResource(android.R.drawable.ic_menu_gallery)
        }
        page.addView(preview, LinearLayout.LayoutParams(-1, dp(340)).apply { bottomMargin = dp(8) })
        progress = ProgressBar(this).apply { isIndeterminate = true; visibility = View.GONE }
        page.addView(progress, LinearLayout.LayoutParams(-1, dp(32)))

        page.addView(row(button("📷 الكاميرا") { openCamera() }, button("🖼 المعرض") { openGallery() }))
        page.addView(label("الفلاتر المحلية — تعمل دون إنترنت"))
        val filters = listOf(
            "كارتون" to "cartoon", "أنمي" to "anime", "رسم بالقلم" to "sketch",
            "ألوان مائية" to "water", "كوميك" to "comic", "ألوان ناعمة" to "soft"
        )
        filters.chunked(2).forEach { pair ->
            page.addView(row(*pair.map { (t, k) -> button(t) { applyFilter(k) } }.toTypedArray()))
        }
        page.addView(label("الذكاء الاصطناعي عبر الإنترنت"))
        endpoint = EditText(this).apply {
            hint = "https://… رابط خدمة AI (API Endpoint)"
            setHintTextColor(Color.GRAY); setTextColor(Color.WHITE); textSize = 13f
            setSingleLine(true); setPadding(dp(12), dp(4), dp(12), dp(4))
            setBackgroundColor(Color.rgb(27, 35, 54))
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        page.addView(endpoint, LinearLayout.LayoutParams(-1, dp(48)).apply { bottomMargin = dp(6) })
        page.addView(button("✨ تحسين الصورة بالذكاء الاصطناعي", true) { applyOnlineAi() })
        page.addView(row(button("↔ الأصل / المعدلة") { togglePreview() }, button("⬇ حفظ") { saveImage() }, button("↗ مشاركة") { shareImage() }))
        status = TextView(this).apply {
            text = "اختر صورة للبدء"; textSize = 13f; setTextColor(Color.LTGRAY)
            gravity = Gravity.CENTER; setPadding(dp(8), dp(12), dp(8), dp(4))
        }
        page.addView(status)
        setContentView(ScrollView(this).apply { addView(page) })
    }

    private fun row(vararg views: View) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        views.forEach { v ->
            addView(v, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(dp(3), dp(3), dp(3), dp(3))
            })
        }
    }

    private fun label(s: String) = TextView(this).apply {
        text = s; textSize = 16f; setTextColor(Color.WHITE)
        setPadding(dp(4), dp(16), dp(4), dp(6)); typeface = Typeface.DEFAULT_BOLD
    }

    private fun button(text: String, primary: Boolean = false, action: () -> Unit) = Button(this).apply {
        this.text = text; textSize = 13f; isAllCaps = false
        setTextColor(Color.WHITE)
        background = GradientDrawable().apply {
            cornerRadius = dp(14).toFloat()
            setColor(if (primary) Color.rgb(236, 72, 153) else Color.rgb(124, 58, 237))
        }
        setOnClickListener { action() }
    }

    private fun ui(block: () -> Unit) { if (!isDestroyed) runOnUiThread(block) }

    private fun runTask(message: String, block: () -> Unit) {
        if (busy) { status.text = "انتظر انتهاء العملية الحالية…"; return }
        busy = true; progress.visibility = View.VISIBLE; status.text = message
        worker.execute {
            try {
                block()
            } catch (t: Throwable) {
                ui { status.text = "حدث خطأ: ${t.localizedMessage ?: t.javaClass.simpleName}" }
            } finally {
                ui { busy = false; progress.visibility = View.GONE }
            }
        }
    }

    // ---------------------------------------------------------------- Input

    private fun openGallery() {
        val i = Intent(Intent.ACTION_GET_CONTENT).apply { type = "image/*" }
        startActivityForResult(Intent.createChooser(i, "اختر صورة"), REQ_GALLERY)
    }

    private fun openCamera() {
        try {
            val dir = File(cacheDir, "camera").apply { mkdirs() }
            val file = File(dir, "capture_${System.currentTimeMillis()}.jpg")
            cameraUri = FileProvider.getUriForFile(this, "$packageName.provider", file)
            val i = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
                putExtra(MediaStore.EXTRA_OUTPUT, cameraUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }
            startActivityForResult(i, REQ_CAMERA)
        } catch (e: Exception) {
            status.text = "تعذر فتح الكاميرا: ${e.localizedMessage}"
        }
    }

    @Deprecated("Legacy callback retained for broad device compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = if (requestCode == REQ_GALLERY) data?.data else cameraUri
        if (uri == null) return
        runTask("جارٍ تحميل الصورة…") {
            val bmp = loadBitmap(uri)
            ui {
                if (bmp != null) {
                    original = bmp; setEdited(bmp)
                    status.text = "تم تحميل الصورة — اختر أحد الفلاتر"
                } else status.text = "لم أتمكن من قراءة الصورة"
            }
        }
    }

    /** Decodes with sampling (avoids OOM), fixes EXIF rotation, limits to 1600px. */
    private fun loadBitmap(uri: Uri): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / sample > 3200) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val raw = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
        val orientation = try {
            contentResolver.openInputStream(uri)?.use {
                ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            } ?: ExifInterface.ORIENTATION_NORMAL
        } catch (e: Exception) { ExifInterface.ORIENTATION_NORMAL }
        return downscale(rotate(raw, orientation), 1600)
    }

    private fun rotate(src: Bitmap, orientation: Int): Bitmap {
        val m = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { m.postRotate(90f); m.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> { m.postRotate(270f); m.postScale(-1f, 1f) }
            else -> return src
        }
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
    }

    private fun downscale(src: Bitmap, maxSide: Int): Bitmap {
        val scale = min(1f, maxSide.toFloat() / max(src.width, src.height))
        if (scale >= 1f) return src.copy(Bitmap.Config.ARGB_8888, true)
        return Bitmap.createScaledBitmap(src, max(1, (src.width * scale).toInt()), max(1, (src.height * scale).toInt()), true)
    }

    private fun setEdited(b: Bitmap) {
        edited = b; showingOriginal = false
        preview.setImageBitmap(b)
    }

    // ---------------------------------------------------------------- Filters

    private fun applyFilter(kind: String) {
        val src = original ?: run { status.text = "اختر صورة أولاً"; return }
        runTask("جارٍ تطبيق الفلتر…") {
            val out = when (kind) {
                "cartoon" -> cartoon(src, 6, 150, 1.15f, false)
                "anime" -> cartoon(src, 8, 230, 1.35f, false)
                "comic" -> cartoon(src, 4, 110, 1.30f, true)
                "sketch" -> sketch(src)
                "water" -> watercolor(src)
                else -> soft(src)
            }
            ui { setEdited(out); status.text = "تم تطبيق الفلتر بنجاح" }
        }
    }

    private fun pack(r: Int, g: Int, b: Int) = (255 shl 24) or (r shl 16) or (g shl 8) or b
    private fun lum(c: Int) = (((c shr 16) and 255) * 299 + ((c shr 8) and 255) * 587 + (c and 255) * 114) / 1000
    private fun pixels(s: Bitmap): IntArray { val p = IntArray(s.width * s.height); s.getPixels(p, 0, s.width, 0, 0, s.width, s.height); return p }
    private fun bitmap(p: IntArray, w: Int, h: Int): Bitmap = Bitmap.createBitmap(p, w, h, Bitmap.Config.ARGB_8888)

    /** Fast separable box blur (running sums, O(n) independent of radius). */
    private fun boxBlur(p: IntArray, w: Int, h: Int, r: Int): IntArray {
        if (r <= 0) return p.copyOf()
        val tmp = IntArray(p.size); val out = IntArray(p.size)
        val div = 2 * r + 1
        for (y in 0 until h) {
            val row = y * w
            var sr = 0; var sg = 0; var sb = 0
            for (i in -r..r) {
                val c = p[row + i.coerceIn(0, w - 1)]
                sr += (c shr 16) and 255; sg += (c shr 8) and 255; sb += c and 255
            }
            for (x in 0 until w) {
                tmp[row + x] = pack(sr / div, sg / div, sb / div)
                val a = p[row + min(w - 1, x + r + 1)]; val b = p[row + max(0, x - r)]
                sr += ((a shr 16) and 255) - ((b shr 16) and 255)
                sg += ((a shr 8) and 255) - ((b shr 8) and 255)
                sb += (a and 255) - (b and 255)
            }
        }
        for (x in 0 until w) {
            var sr = 0; var sg = 0; var sb = 0
            for (i in -r..r) {
                val c = tmp[i.coerceIn(0, h - 1) * w + x]
                sr += (c shr 16) and 255; sg += (c shr 8) and 255; sb += c and 255
            }
            for (y in 0 until h) {
                out[y * w + x] = pack(sr / div, sg / div, sb / div)
                val a = tmp[min(h - 1, y + r + 1) * w + x]; val b = tmp[max(0, y - r) * w + x]
                sr += ((a shr 16) and 255) - ((b shr 16) and 255)
                sg += ((a shr 8) and 255) - ((b shr 8) and 255)
                sb += (a and 255) - (b and 255)
            }
        }
        return out
    }

    /** Sobel edge magnitude on luminance. */
    private fun edgeMap(p: IntArray, w: Int, h: Int): IntArray {
        val g = IntArray(p.size) { lum(p[it]) }
        val m = IntArray(p.size)
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            val i = y * w + x
            val gx = -g[i - w - 1] + g[i - w + 1] - 2 * g[i - 1] + 2 * g[i + 1] - g[i + w - 1] + g[i + w + 1]
            val gy = -g[i - w - 1] - 2 * g[i - w] - g[i - w + 1] + g[i + w - 1] + 2 * g[i + w] + g[i + w + 1]
            m[i] = abs(gx) + abs(gy)
        }
        return m
    }

    private fun posterize(p: IntArray, levels: Int, sat: Float): IntArray {
        val step = 255f / (levels - 1)
        return IntArray(p.size) { i ->
            val c = p[i]
            var r = (c shr 16) and 255; var g = (c shr 8) and 255; var b = c and 255
            val gray = (r * 299 + g * 587 + b * 114) / 1000
            r = (gray + (r - gray) * sat).toInt().coerceIn(0, 255)
            g = (gray + (g - gray) * sat).toInt().coerceIn(0, 255)
            b = (gray + (b - gray) * sat).toInt().coerceIn(0, 255)
            pack(
                ((r / step).roundToInt() * step).toInt().coerceIn(0, 255),
                ((g / step).roundToInt() * step).toInt().coerceIn(0, 255),
                ((b / step).roundToInt() * step).toInt().coerceIn(0, 255)
            )
        }
    }

    private fun cartoon(src: Bitmap, levels: Int, edgeThr: Int, sat: Float, thick: Boolean): Bitmap {
        val w = src.width; val h = src.height
        val p = pixels(src)
        val out = posterize(boxBlur(boxBlur(p, w, h, 2), w, h, 2), levels, sat)
        val edges = edgeMap(boxBlur(p, w, h, 1), w, h)
        val ink = pack(20, 20, 30)
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            var e = edges[i] > edgeThr
            if (thick && !e) {
                if (x > 0 && edges[i - 1] > edgeThr) e = true
                if (y > 0 && edges[i - w] > edgeThr) e = true
            }
            if (e) out[i] = ink
        }
        return bitmap(out, w, h)
    }

    private fun sketch(src: Bitmap): Bitmap {
        val w = src.width; val h = src.height
        val p = pixels(src)
        val gray = IntArray(p.size) { val v = lum(p[it]); pack(v, v, v) }
        val inv = IntArray(p.size) { val v = 255 - (gray[it] and 255); pack(v, v, v) }
        val blur = boxBlur(boxBlur(inv, w, h, 6), w, h, 6)
        val out = IntArray(p.size) {
            val g = gray[it] and 255; val b = blur[it] and 255
            val v = min(255, g * 255 / (256 - b))
            pack(v, v, v)
        }
        return bitmap(out, w, h)
    }

    private fun watercolor(src: Bitmap): Bitmap {
        val w = src.width; val h = src.height
        val smooth = boxBlur(boxBlur(pixels(src), w, h, 3), w, h, 3)
        val out = posterize(smooth, 10, 1.1f)
        for (i in out.indices) {
            val c = out[i]
            out[i] = pack(
                (((c shr 16) and 255) * 92 + 255 * 8) / 100,
                (((c shr 8) and 255) * 92 + 255 * 8) / 100,
                ((c and 255) * 92 + 255 * 8) / 100
            )
        }
        return bitmap(out, w, h)
    }

    private fun soft(src: Bitmap): Bitmap {
        val w = src.width; val h = src.height
        val p = boxBlur(pixels(src), w, h, 2)
        for (i in p.indices) {
            val c = p[i]
            p[i] = pack(
                (((c shr 16) and 255) * 3 + 255) / 4,
                (((c shr 8) and 255) * 3 + 245) / 4,
                ((c and 255) * 3 + 255) / 4
            )
        }
        return bitmap(p, w, h)
    }

    // ---------------------------------------------------------------- Output

    private fun togglePreview() {
        val a = original ?: run { status.text = "اختر صورة أولاً"; return }
        val b = edited ?: a
        showingOriginal = !showingOriginal
        preview.setImageBitmap(if (showingOriginal) a else b)
        status.text = if (showingOriginal) "عرض الصورة الأصلية" else "عرض الصورة المعدلة"
    }

    private fun saveImage() {
        val bmp = edited ?: run { status.text = "لا توجد صورة للحفظ"; return }
        try {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "Cartoonify_${System.currentTimeMillis()}.jpg")
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Cartoonify")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw Exception("تعذر إنشاء الملف")
            contentResolver.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }
            values.clear(); values.put(MediaStore.Images.Media.IS_PENDING, 0)
            contentResolver.update(uri, values, null, null)
            status.text = "تم حفظ الصورة في Pictures/Cartoonify"
        } catch (e: Exception) {
            status.text = "فشل حفظ الصورة: ${e.localizedMessage}"
        }
    }

    private fun shareImage() {
        val bmp = edited ?: run { status.text = "لا توجد صورة للمشاركة"; return }
        try {
            val dir = File(cacheDir, "share").apply { mkdirs() }
            val file = File(dir, "cartoonify_share.jpg")
            file.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
            val uri = FileProvider.getUriForFile(this, "$packageName.provider", file)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "image/jpeg"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(send, "مشاركة الصورة"))
        } catch (e: Exception) {
            status.text = "تعذرت المشاركة: ${e.localizedMessage}"
        }
    }

    private fun applyOnlineAi() {
        val bmp = original ?: run { status.text = "اختر صورة أولاً"; return }
        val api = endpoint.text.toString().trim()
        if (!api.startsWith("https://")) { status.text = "أدخل رابط API يبدأ بـ https://"; return }
        prefs.edit().putString("endpoint", api).apply()
        runTask("جارٍ إرسال الصورة إلى خدمة AI…") {
            val conn = URL(api).openConnection() as HttpURLConnection
            try {
                conn.requestMethod = "POST"; conn.doOutput = true
                conn.connectTimeout = 20000; conn.readTimeout = 60000
                conn.setRequestProperty("Content-Type", "image/jpeg")
                val bytes = ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }.toByteArray()
                conn.outputStream.use { it.write(bytes) }
                if (conn.responseCode !in 200..299) throw Exception("HTTP ${conn.responseCode}")
                val result = conn.inputStream.use { BitmapFactory.decodeStream(it) }
                    ?: throw Exception("استجابة API ليست صورة JPEG/PNG مباشرة")
                val out = downscale(result, 2000)
                ui { setEdited(out); status.text = "اكتملت معالجة الذكاء الاصطناعي" }
            } finally {
                conn.disconnect()
            }
        }
    }

    companion object {
        const val REQ_GALLERY = 101
        const val REQ_CAMERA = 102
    }
}
