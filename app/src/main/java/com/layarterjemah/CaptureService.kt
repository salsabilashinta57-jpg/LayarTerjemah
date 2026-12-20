package com.layarterjemah

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlin.math.abs

enum class TranslationMode(val key: String, val label: String) {
    PLAIN("plain", "Teks Biasa"),
    CHAT("chat", "Chat"),
    NOVEL("novel", "Novel"),
    COMIC("comic", "Komik"),
    MANGA_JP("manga_jp", "Manga (Jepang)"),
    MANGA_EN("manga_en", "Manga (English)"),
    MANHWA_KR("manhwa_kr", "Manhwa (Korea)"),
    MANHWA_EN("manhwa_en", "Manhwa (English)"),
    MANHUA("manhua", "Manhua");

    companion object {
        fun fromKey(key: String?): TranslationMode =
            entries.firstOrNull { it.key == key } ?: PLAIN
    }
}

class CaptureService : Service() {

    private lateinit var wm: WindowManager
    private var projection: MediaProjection? = null
    private var reader: ImageReader? = null
    private var vdisplay: VirtualDisplay? = null
    private var sw = 0
    private var sh = 0
    private var dpi = 0

    private var button: TextView? = null
    private var buttonLp: WindowManager.LayoutParams? = null
    private var result: ResultView? = null
    private var busy = false

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val translators = HashMap<String, Translator>()
    private val recognizers = HashMap<Int, TextRecognizer>()
    private val langId by lazy { LanguageIdentification.getClient() }
    private val fallbackLang = arrayOf("en", "zh", "ja", "ko")

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (projection != null) return START_NOT_STICKY
        startFg()

        val code = intent?.getIntExtra("code", 0) ?: 0
        @Suppress("DEPRECATION")
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33)
            intent?.getParcelableExtra("data", Intent::class.java)
        else intent?.getParcelableExtra("data")
        if (data == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val p = mpm.getMediaProjection(code, data)
        projection = p
        p.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                stopSelf()
            }
        }, Handler(Looper.getMainLooper()))

        readMetrics()
        reader = ImageReader.newInstance(sw, sh, PixelFormat.RGBA_8888, 2)
        vdisplay = p.createVirtualDisplay(
            "layar", sw, sh, dpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader!!.surface, null, null
        )
        addButton()
        toast("Layar Terjemah siap")
        return START_NOT_STICKY
    }

    private fun startFg() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel("cap", "Layar Terjemah", NotificationManager.IMPORTANCE_LOW)
        )
        val n = Notification.Builder(this, "cap")
            .setContentTitle("Layar Terjemah aktif")
            .setContentText("Ketuk tombol biru 文A untuk menerjemahkan layar")
            .setSmallIcon(android.R.drawable.ic_menu_search)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(1, n)
        }
    }

    @Suppress("DEPRECATION")
    private fun readMetrics() {
        val m = DisplayMetrics()
        wm.defaultDisplay.getRealMetrics(m)
        sw = m.widthPixels
        sh = m.heightPixels
        dpi = m.densityDpi
    }

    /** Menyesuaikan ukuran tangkapan jika layar diputar. */
    private fun ensureSize() {
        val ow = sw
        val oh = sh
        readMetrics()
        if (ow != sw || oh != sh) {
            reader?.close()
            reader = ImageReader.newInstance(sw, sh, PixelFormat.RGBA_8888, 2)
            vdisplay?.setSurface(reader!!.surface)
            vdisplay?.resize(sw, sh, dpi)
        }
    }

    private fun addButton() {
        val d = resources.displayMetrics.density
        val size = (52 * d).toInt()
        val b = TextView(this).apply {
            text = "文A"
            textSize = 16f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xCC1E88E5.toInt())
            }
        }
        val lp = WindowManager.LayoutParams(
            size, size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 20
            y = 400
        }
        var sx = 0
        var sy = 0
        var dx = 0f
        var dy = 0f
        var moved = false
        b.setOnTouchListener { v, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    sx = lp.x; sy = lp.y
                    dx = e.rawX; dy = e.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val ox = (e.rawX - dx).toInt()
                    val oy = (e.rawY - dy).toInt()
                    if (abs(ox) > 12 || abs(oy) > 12) moved = true
                    if (moved) {
                        lp.x = sx + ox
                        lp.y = sy + oy
                        wm.updateViewLayout(v, lp)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) onTap()
                    true
                }
                else -> false
            }
        }
        wm.addView(b, lp)
        button = b
        buttonLp = lp
    }

    private fun onTap() {
        toast("Diketuk...")
        if (result != null) removeResult() else translateScreen()
    }

    private fun removeResult() {
        result?.let { runCatching { wm.removeView(it) } }
        result = null
    }

    private var statusView: TextView? = null
    private val uiHandler = Handler(Looper.getMainLooper())
    private val hideStatus = Runnable {
        statusView?.let { runCatching { wm.removeView(it) } }
        statusView = null
    }

    /** Status ditampilkan sebagai overlay sendiri (toast sering diblokir MIUI). */
    private fun toast(msg: String) {
        try {
            uiHandler.removeCallbacks(hideStatus)
            var tv = statusView
            if (tv == null) {
                tv = TextView(this).apply {
                    textSize = 14f
                    setTextColor(Color.WHITE)
                    setPadding(32, 20, 32, 20)
                    background = GradientDrawable().apply {
                        cornerRadius = 24f
                        setColor(0xEE000000.toInt())
                    }
                }
                val lp = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                    y = 220
                }
                wm.addView(tv, lp)
                statusView = tv
            }
            tv.text = msg
            uiHandler.postDelayed(hideStatus, 4000)
        } catch (e: Exception) {
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }
    }

    private fun translateScreen() {
        if (busy) { toast("Masih memproses..."); return }
        busy = true
        val btn = button ?: run { busy = false; return }
        btn.visibility = android.view.View.GONE
        scope.launch {
            var bmp: Bitmap? = null
            try {
                delay(350)
                bmp = grabBitmap()
                btn.visibility = android.view.View.VISIBLE
                if (bmp == null) {
                    toast("Gagal menangkap layar")
                    return@launch
                }
                toast("Layar tertangkap ${bmp.width}x${bmp.height}, membaca teks...")
                val items = process(bmp)
                if (items.isEmpty()) {
                    toast("Tidak ada teks asing terdeteksi")
                } else {
                    showResult(items)
                }
            } catch (e: Exception) {
                btn.visibility = android.view.View.VISIBLE
                toast("Gagal: ${e.javaClass.simpleName}: ${e.message}")
            } finally {
                bmp?.recycle()
                busy = false
            }
        }
    }

    private suspend fun grabBitmap(): Bitmap? {
        ensureSize()
        val r = reader ?: return null
        repeat(15) {
            val img = r.acquireLatestImage()
            if (img != null) {
                try {
                    val plane = img.planes[0]
                    val w = img.width
                    val h = img.height
                    val pad = plane.rowStride - plane.pixelStride * w
                    val full = Bitmap.createBitmap(
                        w + pad / plane.pixelStride, h, Bitmap.Config.ARGB_8888
                    )
                    full.copyPixelsFromBuffer(plane.buffer)
                    if (pad == 0) return full
                    val cropped = Bitmap.createBitmap(full, 0, 0, w, h)
                    full.recycle()
                    return cropped
                } finally {
                    img.close()
                }
            }
            delay(100)
        }
        return null
    }

    private fun recognizer(idx: Int): TextRecognizer = recognizers.getOrPut(idx) {
        when (idx) {
            1 -> TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
            2 -> TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
            3 -> TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build())
            else -> TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        }
    }

    private val scriptOf = intArrayOf(0, 1, 2, 3, 2, 1, 3, 0)

    private suspend fun process(bmp: Bitmap): List<Item> {
        val mode = getSharedPreferences("p", MODE_PRIVATE).getInt("mode", 0).coerceIn(0, 7)
        val idx = scriptOf[mode]
        val comic = mode >= 4
        val scale = if (comic) 1.5f else 1f
        val src = if (comic) {
            Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true)
        } else bmp
        val text = try {
            recognizer(idx).process(InputImage.fromBitmap(src, 0)).await()
        } finally {
            if (src !== bmp) src.recycle()
        }
        toast("Terbaca ${text.textBlocks.size} blok teks, menerjemahkan...")

        val joiner = if (idx == 1 || idx == 2) "" else " "
        val groups: List<Pair<Rect, String>> = if (comic) {
            clusterLines(text, scale, joiner)
        } else {
            text.textBlocks.mapNotNull { b ->
                val box = b.boundingBox ?: return@mapNotNull null
                Pair(box, b.text.replace("\n", joiner))
            }
        }

        val out = ArrayList<Item>()
        for ((box, raw) in groups.take(40)) {
            val clean = raw.trim()
            if (clean.length < 2) continue
            val tr = translateText(clean, fallbackLang[idx]) ?: continue
            val bg = sampleBg(bmp, box)
            val lum = 0.299 * Color.red(bg) + 0.587 * Color.green(bg) + 0.114 * Color.blue(bg)
            val fg = if (lum > 140) 0xFF111111.toInt() else 0xFFF5F5F5.toInt()
            out.add(Item(box, tr, bg, fg))
        }
        return out
    }

    private class Ln(val box: Rect, val txt: String)

    /** Menggabungkan baris-baris yang berdekatan menjadi satu balon/kalimat. */
    private fun clusterLines(text: Text, scale: Float, joiner: String): List<Pair<Rect, String>> {
        val lines = ArrayList<Ln>()
        for (b in text.textBlocks) {
            for (l in b.lines) {
                val r = l.boundingBox ?: continue
                if (l.text.isBlank()) continue
                lines.add(
                    Ln(
                        Rect(
                            (r.left / scale).toInt(), (r.top / scale).toInt(),
                            (r.right / scale).toInt(), (r.bottom / scale).toInt()
                        ),
                        l.text
                    )
                )
            }
        }
        val n = lines.size
        val parent = IntArray(n) { it }
        fun find(x: Int): Int {
            var a = x
            while (parent[a] != a) {
                parent[a] = parent[parent[a]]
                a = parent[a]
            }
            return a
        }
        for (i in 0 until n) {
            for (j in i + 1 until n) {
                val a = lines[i].box
                val b = lines[j].box
                val thin = minOf(minOf(a.width(), a.height()), minOf(b.width(), b.height()))
                val m = (0.9f * thin).toInt().coerceIn(6, 48)
                if (a.left - m < b.right && b.left - m < a.right &&
                    a.top - m < b.bottom && b.top - m < a.bottom
                ) {
                    parent[find(i)] = find(j)
                }
            }
        }
        val groups = HashMap<Int, MutableList<Ln>>()
        for (i in 0 until n) groups.getOrPut(find(i)) { ArrayList() }.add(lines[i])

        val out = ArrayList<Pair<Rect, String>>()
        for (members in groups.values) {
            val vertical = members.count { it.box.height() > it.box.width() * 1.3f } * 2 > members.size
            val sorted = if (vertical) {
                members.sortedWith(compareByDescending<Ln> { it.box.centerX() }.thenBy { it.box.top })
            } else {
                members.sortedWith(compareBy<Ln>({ it.box.top }, { it.box.left }))
            }
            val union = Rect(sorted[0].box)
            for (m in sorted) union.union(m.box)
            out.add(Pair(union, sorted.joinToString(joiner) { it.txt }))
        }
        return out
    }

    /** Warna latar di sekitar teks (nilai tengah tepi kotak), agar penutup menyatu dengan gambar. */
    private fun sampleBg(bmp: Bitmap, box: Rect): Int {
        val rs = ArrayList<Int>()
        val gs = ArrayList<Int>()
        val bs = ArrayList<Int>()
        val l = (box.left - 4).coerceIn(0, bmp.width - 1)
        val r = (box.right + 4).coerceIn(0, bmp.width - 1)
        val t = (box.top - 4).coerceIn(0, bmp.height - 1)
        val b = (box.bottom + 4).coerceIn(0, bmp.height - 1)
        fun add(x: Int, y: Int) {
            val c = bmp.getPixel(x, y)
            rs.add(Color.red(c))
            gs.add(Color.green(c))
            bs.add(Color.blue(c))
        }
        for (i in 0..10) {
            val x = l + (r - l) * i / 10
            val y = t + (b - t) * i / 10
            add(x, t); add(x, b); add(l, y); add(r, y)
        }
        fun med(v: MutableList<Int>): Int {
            v.sort()
            return v[v.size / 2]
        }
        return Color.rgb(med(rs), med(gs), med(bs))
    }

private fun naturalizeId(raw: String): String {
    var out = raw.replace(Regex("[ \t]+"), " ")
        .replace(Regex(" ?([.,!?;:])"), "$1")
        .trim()
    val rules = listOf(
        Regex("\bAku\b", RegexOption.IGNORE_CASE) to "Aku",
        Regex("\bKamu\b", RegexOption.IGNORE_CASE) to "Kamu",
        Regex("\bTidak apa-apa\b", RegexOption.IGNORE_CASE) to "Enggak apa-apa",
        Regex("\bTerima kasih banyak\b", RegexOption.IGNORE_CASE) to "Makasih banyak",
        Regex("\bApakah kamu\b", RegexOption.IGNORE_CASE) to "Kamu",
        Regex("\bSaya tidak tahu\b", RegexOption.IGNORE_CASE) to "Aku enggak tahu",
        Regex("\bSangat bagus\b", RegexOption.IGNORE_CASE) to "Bagus banget"
    )
    for ((pattern, replacement) in rules) {
        out = pattern.replace(out, replacement)
    }
    return out
}

    private fun getCurrentMode(): TranslationMode {
    val prefs = getSharedPreferences("layar_terjemah_prefs", MODE_PRIVATE)
    return TranslationMode.fromKey(prefs.getString("translation_mode", TranslationMode.PLAIN.key))
}

private fun setCurrentMode(mode: TranslationMode) {
    val prefs = getSharedPreferences("layar_terjemah_prefs", MODE_PRIVATE)
    prefs.edit().putString("translation_mode", mode.key).apply()
}

private fun joinBrokenLines(text: String, mode: TranslationMode): String {
    val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
    if (lines.isEmpty()) return ""
    if (mode == TranslationMode.CHAT) {
        return lines.joinToString(" / ")
    }
    val sb = StringBuilder()
    for ((i, line) in lines.withIndex()) {
        if (i == 0) {
            sb.append(line)
            continue
        }
        val prev = sb.toString()
        val endsSentence = prev.endsWith(".") || prev.endsWith("!") || prev.endsWith("?") || prev.endsWith(":")
        val endsHyphen = prev.endsWith("-")
        if (endsHyphen) {
            sb.setLength(sb.length - 1)
            sb.append(line)
        } else if (endsSentence && mode == TranslationMode.NOVEL) {
            sb.append(" ").append(line)
        } else {
            sb.append(" ").append(line)
        }
    }
    return sb.toString()
}

private fun capitalizeSentenceStart(input: String): String {
    if (input.isEmpty()) return input
    return input.replace(Regex("(^|[.!?]+\s+)([a-z])")) { m ->
        m.groupValues[1] + m.groupValues[2].uppercase()
    }
}

private fun naturalizeId(raw: String, mode: TranslationMode = TranslationMode.PLAIN): String {
    var out = raw.replace(Regex("[\r\n\t]+"), " ")
        .replace(Regex("[ ]{2,}"), " ")
        .replace(Regex(" ?([.,!?;:])"), "$1")
        .replace(Regex("([(\[\x22']) "), "$1")
        .replace(Regex(" ([)\]\x22'])"), "$1")
        .replace(Regex("\s*([.!?])\s*"), "$1 ")
        .trim()

    val baseRules = listOf(
        Regex("\bTidak apa-apa\b", RegexOption.IGNORE_CASE) to "Enggak apa-apa",
        Regex("\bTerima kasih banyak\b", RegexOption.IGNORE_CASE) to "Makasih banyak",
        Regex("\bApakah kamu\b", RegexOption.IGNORE_CASE) to "Kamu",
        Regex("\bSaya tidak tahu\b", RegexOption.IGNORE_CASE) to "Aku enggak tahu",
        Regex("\bSangat bagus\b", RegexOption.IGNORE_CASE) to "Bagus banget"
    )

    val modeRules = when (mode) {
        TranslationMode.PLAIN -> emptyList()
        TranslationMode.CHAT -> listOf(
            Regex("\bsaya\b", RegexOption.IGNORE_CASE) to "aku",
            Regex("\bkamu\b", RegexOption.IGNORE_CASE) to "kamu",
            Regex("\btidak\b", RegexOption.IGNORE_CASE) to "enggak",
            Regex("\bsangat\b", RegexOption.IGNORE_CASE) to "banget"
        )
        TranslationMode.NOVEL -> listOf(
            Regex("\bengggak\b", RegexOption.IGNORE_CASE) to "tidak",
            Regex("\bbanget\b", RegexOption.IGNORE_CASE) to "sekali"
        )
        TranslationMode.COMIC,
        TranslationMode.MANGA_JP,
        TranslationMode.MANGA_EN,
        TranslationMode.MANHWA_KR,
        TranslationMode.MANHWA_EN,
        TranslationMode.MANHUA -> listOf(
            Regex("\bsaya\b", RegexOption.IGNORE_CASE) to "aku",
            Regex("\btidak\b", RegexOption.IGNORE_CASE) to "enggak",
            Regex("\bsangat\b", RegexOption.IGNORE_CASE) to "banget"
        )
    }

    for ((pattern, replacement) in baseRules + modeRules) {
        out = pattern.replace(out, replacement)
    }

    out = out.replace(Regex("[ ]{2,}"), " ").trim()
    return capitalizeSentenceStart(out)
}

    private suspend fun translateText(text: String, fallback: String): String? {
        var tag = langId.identifyLanguage(text).await()
        if (tag == "und") tag = fallback
        if (tag == "id") return null
        val src = TranslateLanguage.fromLanguageTag(tag) ?: return null
        val tr = translators.getOrPut(src) {
            Translation.getClient(
                TranslatorOptions.Builder()
                    .setSourceLanguage(src)
                    .setTargetLanguage(TranslateLanguage.INDONESIAN)
                    .build()
            )
        }
        tr.downloadModelIfNeeded(DownloadConditions.Builder().build()).await()
        val mode = getCurrentMode()
        val preparedText = joinBrokenLines(text, mode)
        val translated = tr.translate(preparedText).await()
        return naturalizeId(translated, mode)
    }

    private fun showResult(items: List<Item>) {
        val v = ResultView(this, items)
        v.setOnClickListener { removeResult() }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        if (Build.VERSION.SDK_INT >= 28) {
            lp.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        wm.addView(v, lp)
        result = v
        // Pindahkan tombol ke lapisan paling atas agar tetap bisa diketuk.
        button?.let {
            wm.removeView(it)
            wm.addView(it, buttonLp)
        }
    }

    override fun onDestroy() {
        uiHandler.removeCallbacks(hideStatus)
        statusView?.let { runCatching { wm.removeView(it) } }
        scope.cancel()
        removeResult()
        button?.let { runCatching { wm.removeView(it) } }
        button = null
        vdisplay?.release()
        reader?.close()
        projection?.stop()
        translators.values.forEach { it.close() }
        recognizers.values.forEach { it.close() }
        super.onDestroy()
    }
}
