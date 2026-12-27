package id.brankasakun

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import android.widget.ImageView
import kotlin.math.min

/** Clean blue/white palette inspired by the user's reference, plus a navy dark variant. */
data class Palette(
    val dark: Boolean,
    val bg: Int,
    val surface: Int,
    val surfaceAlt: Int,
    val text: Int,
    val muted: Int,
    val accent: Int,
    val accent2: Int,
    /** Warna aksen khusus teks/ikon kecil agar kontrasnya cukup. */
    val accentText: Int,
    val border: Int,
    val chip: Int,
    val danger: Int,
    val dangerSurface: Int,
    val decor: Int,
    val decorRing: Int
) {
    companion object {
        fun of(dark: Boolean): Palette = if (!dark) Palette(
            dark = false,
            bg = Color.rgb(238, 244, 255),
            surface = Color.WHITE,
            surfaceAlt = Color.rgb(234, 241, 255),
            text = Color.rgb(11, 27, 58),
            muted = Color.rgb(92, 108, 135),
            accent = Color.rgb(10, 90, 240),
            accent2 = Color.rgb(0, 163, 255),
            accentText = Color.rgb(10, 90, 240),
            border = Color.rgb(217, 230, 255),
            chip = Color.rgb(227, 237, 255),
            danger = Color.rgb(201, 38, 28),
            dangerSurface = Color.rgb(255, 238, 236),
            decor = Color.argb(70, 147, 197, 253),
            decorRing = Color.argb(90, 96, 165, 250)
        ) else Palette(
            dark = true,
            bg = Color.rgb(7, 20, 38),
            surface = Color.rgb(16, 35, 63),
            surfaceAlt = Color.rgb(22, 46, 82),
            text = Color.rgb(242, 247, 255),
            muted = Color.rgb(169, 188, 216),
            accent = Color.rgb(46, 125, 255),
            accent2 = Color.rgb(56, 189, 248),
            accentText = Color.rgb(100, 165, 255),
            border = Color.rgb(36, 70, 110),
            chip = Color.rgb(23, 52, 92),
            danger = Color.rgb(255, 138, 128),
            dangerSurface = Color.rgb(74, 28, 34),
            decor = Color.argb(55, 37, 99, 235),
            decorRing = Color.argb(80, 56, 189, 248)
        )
    }
}

/** Soft blue circles/rings in the corners, behind the scrollable content. */
class DecorView(context: Context, private val palette: Palette) : View(context) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = palette.decor }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = palette.decorRing
    }

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat(); val h = height.toFloat()
        val d = resources.displayMetrics.density
        ring.strokeWidth = 1.5f * d
        // Top-left blob + ring
        canvas.drawCircle(-w * 0.08f, -h * 0.02f, w * 0.34f, fill)
        canvas.drawCircle(-w * 0.08f, -h * 0.02f, w * 0.40f, ring)
        // Top-right small circle
        canvas.drawCircle(w * 1.02f, h * 0.16f, w * 0.20f, fill)
        // Bottom-right blob + ring
        canvas.drawCircle(w * 1.05f, h * 1.02f, w * 0.42f, fill)
        canvas.drawCircle(w * 1.05f, h * 1.02f, w * 0.50f, ring)
        // Bottom-left faint circle
        canvas.drawCircle(-w * 0.12f, h * 0.98f, w * 0.26f, fill)
    }
}

/**
 * Original abstract blue wave mark (three flowing ribbons), drawn
 * programmatically. Inspired by the reference's blue emblem, not a copy of
 * any brand logo.
 */
class LogoView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    /** Path pita yang dipakai ulang tiap gambar, tidak dialokasi ulang. */
    private val ribbonPath = Path()

    /** Gradien tiga pita yang di-cache selama ukuran tidak berubah. */
    private val ribbonGradients = arrayOfNulls<LinearGradient>(3)
    private var gradientKey = 0L

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val s = min(width, height).toFloat()
        val ox = (width - s) / 2f; val oy = (height - s) / 2f
        fun ribbon(index: Int, top: Float, bottom: Float, colors: IntArray, xShift: Float) {
            val p = ribbonPath.apply {
                reset()
                moveTo(ox + s * (0.30f + xShift), oy + s * bottom)
                cubicTo(
                    ox + s * (0.18f + xShift), oy + s * (bottom - 0.18f),
                    ox + s * (0.42f + xShift), oy + s * (top + 0.22f),
                    ox + s * (0.52f + xShift), oy + s * top
                )
                cubicTo(
                    ox + s * (0.60f + xShift), oy + s * (top + 0.16f),
                    ox + s * (0.44f + xShift), oy + s * (bottom - 0.20f),
                    ox + s * (0.52f + xShift), oy + s * bottom
                )
                cubicTo(
                    ox + s * (0.44f + xShift), oy + s * (bottom + 0.03f),
                    ox + s * (0.36f + xShift), oy + s * (bottom + 0.03f),
                    ox + s * (0.30f + xShift), oy + s * bottom
                )
                close()
            }
            val key = (width.toLong() shl 32) or height.toLong()
            if (key != gradientKey) {
                gradientKey = key
                ribbonGradients.fill(null)
            }
            paint.shader = ribbonGradients[index] ?: LinearGradient(
                ox, oy + s * top, ox + s, oy + s * bottom, colors, null, Shader.TileMode.CLAMP
            ).also { ribbonGradients[index] = it }
            canvas.drawPath(p, paint)
            paint.shader = null
        }
        ribbon(0, 0.34f, 0.86f, intArrayOf(Color.rgb(0, 163, 255), Color.rgb(8, 47, 180)), -0.14f)
        ribbon(1, 0.20f, 0.74f, intArrayOf(Color.rgb(56, 189, 248), Color.rgb(22, 99, 255)), 0.0f)
        ribbon(2, 0.08f, 0.60f, intArrayOf(Color.WHITE, Color.rgb(147, 197, 253)), 0.14f)
    }
}

/** Minimal stroke icons drawn on canvas; [kind] selects the glyph. */
class IconView(context: Context, private val kind: String, color: Int) : View(context) {
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        this.color = color
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        this.color = color
    }

    /** Path dan persegi yang dipakai ulang tiap gambar. */
    private val cachedPath = Path()
    private val cachedRect = RectF()

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val s = min(width, height).toFloat()
        val ox = (width - s) / 2f; val oy = (height - s) / 2f
        fun x(f: Float) = ox + s * f
        fun y(f: Float) = oy + s * f
        stroke.strokeWidth = s * 0.085f
        when (kind) {
            "moon" -> {
                val p = cachedPath.apply {
                    reset()
                    moveTo(x(0.72f), y(0.14f))
                    cubicTo(x(0.38f), y(0.22f), x(0.20f), y(0.48f), x(0.24f), y(0.68f))
                    cubicTo(x(0.28f), y(0.88f), x(0.52f), y(0.98f), x(0.78f), y(0.86f))
                    cubicTo(x(0.58f), y(0.80f), x(0.46f), y(0.64f), x(0.48f), y(0.46f))
                    cubicTo(x(0.50f), y(0.30f), x(0.58f), y(0.20f), x(0.72f), y(0.14f))
                    close()
                }
                canvas.drawPath(p, fill)
            }
            "sun" -> {
                canvas.drawCircle(x(0.5f), y(0.5f), s * 0.20f, fill)
                for (i in 0 until 8) {
                    val a = Math.PI * i / 4
                    val c = kotlin.math.cos(a).toFloat(); val sn = kotlin.math.sin(a).toFloat()
                    canvas.drawLine(
                        x(0.5f + 0.30f * c), y(0.5f + 0.30f * sn),
                        x(0.5f + 0.42f * c), y(0.5f + 0.42f * sn), stroke
                    )
                }
            }
            "user" -> {
                canvas.drawCircle(x(0.5f), y(0.34f), s * 0.17f, stroke)
                canvas.drawArc(cachedRect.apply { set(x(0.18f), y(0.55f), x(0.82f), y(1.05f)) }, 180f, 180f, false, stroke)
            }
            "lock" -> {
                canvas.drawArc(cachedRect.apply { set(x(0.30f), y(0.10f), x(0.70f), y(0.58f)) }, 180f, 180f, false, stroke)
                canvas.drawRoundRect(cachedRect.apply { set(x(0.20f), y(0.42f), x(0.80f), y(0.90f)) }, s * 0.10f, s * 0.10f, stroke)
                canvas.drawCircle(x(0.5f), y(0.63f), s * 0.055f, fill)
                canvas.drawLine(x(0.5f), y(0.66f), x(0.5f), y(0.76f), stroke)
            }
            "key" -> {
                canvas.drawCircle(x(0.36f), y(0.64f), s * 0.20f, stroke)
                canvas.drawLine(x(0.50f), y(0.50f), x(0.86f), y(0.14f), stroke)
                canvas.drawLine(x(0.70f), y(0.30f), x(0.82f), y(0.42f), stroke)
                canvas.drawLine(x(0.58f), y(0.42f), x(0.68f), y(0.52f), stroke)
            }
            "eye", "eyeOff" -> {
                val p = cachedPath.apply {
                    reset()
                    moveTo(x(0.06f), y(0.5f))
                    cubicTo(x(0.28f), y(0.18f), x(0.72f), y(0.18f), x(0.94f), y(0.5f))
                    cubicTo(x(0.72f), y(0.82f), x(0.28f), y(0.82f), x(0.06f), y(0.5f))
                    close()
                }
                canvas.drawPath(p, stroke)
                canvas.drawCircle(x(0.5f), y(0.5f), s * 0.13f, stroke)
                if (kind == "eyeOff") canvas.drawLine(x(0.14f), y(0.86f), x(0.86f), y(0.14f), stroke)
            }
            "search" -> {
                canvas.drawCircle(x(0.42f), y(0.42f), s * 0.28f, stroke)
                canvas.drawLine(x(0.63f), y(0.63f), x(0.90f), y(0.90f), stroke)
            }
            "copy" -> {
                canvas.drawRoundRect(cachedRect.apply { set(x(0.32f), y(0.32f), x(0.88f), y(0.88f)) }, s * 0.10f, s * 0.10f, stroke)
                val p = cachedPath.apply {
                    reset()
                    moveTo(x(0.68f), y(0.32f)); lineTo(x(0.68f), y(0.20f))
                    cubicTo(x(0.68f), y(0.13f), x(0.62f), y(0.10f), x(0.54f), y(0.10f))
                    lineTo(x(0.24f), y(0.10f))
                    cubicTo(x(0.16f), y(0.10f), x(0.12f), y(0.16f), x(0.12f), y(0.24f))
                    lineTo(x(0.12f), y(0.62f))
                }
                canvas.drawPath(p, stroke)
            }
            "plus" -> {
                canvas.drawLine(x(0.5f), y(0.16f), x(0.5f), y(0.84f), stroke)
                canvas.drawLine(x(0.16f), y(0.5f), x(0.84f), y(0.5f), stroke)
            }
            // Tanda × untuk menghapus isi kolom pencarian.
            "close" -> {
                canvas.drawLine(x(0.24f), y(0.24f), x(0.76f), y(0.76f), stroke)
                canvas.drawLine(x(0.76f), y(0.24f), x(0.24f), y(0.76f), stroke)
            }
            "edit" -> {
                val p = cachedPath.apply {
                    reset()
                    moveTo(x(0.16f), y(0.84f)); lineTo(x(0.20f), y(0.64f))
                    lineTo(x(0.68f), y(0.16f)); lineTo(x(0.84f), y(0.32f))
                    lineTo(x(0.36f), y(0.80f)); close()
                }
                canvas.drawPath(p, stroke)
            }
            "trash" -> {
                canvas.drawLine(x(0.16f), y(0.26f), x(0.84f), y(0.26f), stroke)
                canvas.drawLine(x(0.38f), y(0.26f), x(0.42f), y(0.14f), stroke)
                canvas.drawLine(x(0.62f), y(0.26f), x(0.58f), y(0.14f), stroke)
                canvas.drawRoundRect(cachedRect.apply { set(x(0.24f), y(0.26f), x(0.76f), y(0.90f)) }, s * 0.06f, s * 0.06f, stroke)
                canvas.drawLine(x(0.42f), y(0.42f), x(0.42f), y(0.74f), stroke)
                canvas.drawLine(x(0.58f), y(0.42f), x(0.58f), y(0.74f), stroke)
            }
            "globe" -> {
                canvas.drawCircle(x(0.5f), y(0.5f), s * 0.38f, stroke)
                canvas.drawLine(x(0.12f), y(0.5f), x(0.88f), y(0.5f), stroke)
                canvas.drawArc(cachedRect.apply { set(x(0.32f), y(0.12f), x(0.68f), y(0.88f)) }, 90f, 180f, false, stroke)
                canvas.drawArc(cachedRect.apply { set(x(0.32f), y(0.12f), x(0.68f), y(0.88f)) }, 270f, 180f, false, stroke)
            }
            "mail" -> {
                canvas.drawRoundRect(cachedRect.apply { set(x(0.10f), y(0.22f), x(0.90f), y(0.78f)) }, s * 0.08f, s * 0.08f, stroke)
                val p = cachedPath.apply {
                    reset()
                    moveTo(x(0.14f), y(0.28f)); lineTo(x(0.5f), y(0.56f)); lineTo(x(0.86f), y(0.28f))
                }
                canvas.drawPath(p, stroke)
            }
            "shield" -> {
                val p = cachedPath.apply {
                    reset()
                    moveTo(x(0.5f), y(0.08f)); lineTo(x(0.84f), y(0.20f))
                    cubicTo(x(0.84f), y(0.55f), x(0.70f), y(0.80f), x(0.5f), y(0.94f))
                    cubicTo(x(0.30f), y(0.80f), x(0.16f), y(0.55f), x(0.16f), y(0.20f))
                    close()
                }
                canvas.drawPath(p, stroke)
                val c = cachedPath.apply {
                    reset()
                    moveTo(x(0.36f), y(0.50f)); lineTo(x(0.47f), y(0.62f)); lineTo(x(0.66f), y(0.38f))
                }
                canvas.drawPath(c, stroke)
            }
            "tag" -> {
                val p = cachedPath.apply {
                    reset()
                    moveTo(x(0.14f), y(0.14f)); lineTo(x(0.52f), y(0.14f))
                    lineTo(x(0.88f), y(0.50f)); lineTo(x(0.50f), y(0.88f))
                    lineTo(x(0.14f), y(0.52f)); close()
                }
                canvas.drawPath(p, stroke)
                canvas.drawCircle(x(0.32f), y(0.32f), s * 0.055f, fill)
            }
            "note" -> {
                canvas.drawRoundRect(cachedRect.apply { set(x(0.20f), y(0.10f), x(0.80f), y(0.90f)) }, s * 0.08f, s * 0.08f, stroke)
                canvas.drawLine(x(0.34f), y(0.34f), x(0.66f), y(0.34f), stroke)
                canvas.drawLine(x(0.34f), y(0.52f), x(0.66f), y(0.52f), stroke)
                canvas.drawLine(x(0.34f), y(0.70f), x(0.54f), y(0.70f), stroke)
            }
            "backup" -> {
                // Archive box: a complete lid, body, and handle remain legible
                // at the 22dp bottom-navigation size.
                canvas.drawRoundRect(
                    cachedRect.apply { set(x(0.14f), y(0.18f), x(0.86f), y(0.38f)) },
                    s * 0.06f, s * 0.06f, stroke
                )
                val body = cachedPath.apply {
                    reset()
                    moveTo(x(0.21f), y(0.38f))
                    lineTo(x(0.21f), y(0.78f))
                    cubicTo(x(0.21f), y(0.84f), x(0.25f), y(0.88f), x(0.31f), y(0.88f))
                    lineTo(x(0.69f), y(0.88f))
                    cubicTo(x(0.75f), y(0.88f), x(0.79f), y(0.84f), x(0.79f), y(0.78f))
                    lineTo(x(0.79f), y(0.38f))
                }
                canvas.drawPath(body, stroke)
                canvas.drawLine(x(0.40f), y(0.58f), x(0.60f), y(0.58f), stroke)
            }
            "export", "import" -> {
                // Shared open tray; only the arrow direction changes, making
                // export (up/out) and import (down/in) easy to distinguish.
                val tray = cachedPath.apply {
                    reset()
                    moveTo(x(0.16f), y(0.58f))
                    lineTo(x(0.16f), y(0.78f))
                    cubicTo(x(0.16f), y(0.84f), x(0.20f), y(0.88f), x(0.26f), y(0.88f))
                    lineTo(x(0.74f), y(0.88f))
                    cubicTo(x(0.80f), y(0.88f), x(0.84f), y(0.84f), x(0.84f), y(0.78f))
                    lineTo(x(0.84f), y(0.58f))
                }
                canvas.drawPath(tray, stroke)
                if (kind == "export") {
                    canvas.drawLine(x(0.50f), y(0.64f), x(0.50f), y(0.20f), stroke)
                    val head = cachedPath.apply {
                        reset()
                        moveTo(x(0.33f), y(0.37f))
                        lineTo(x(0.50f), y(0.20f))
                        lineTo(x(0.67f), y(0.37f))
                    }
                    canvas.drawPath(head, stroke)
                } else {
                    canvas.drawLine(x(0.50f), y(0.16f), x(0.50f), y(0.60f), stroke)
                    val head = cachedPath.apply {
                        reset()
                        moveTo(x(0.33f), y(0.43f))
                        lineTo(x(0.50f), y(0.60f))
                        lineTo(x(0.67f), y(0.43f))
                    }
                    canvas.drawPath(head, stroke)
                }
            }
            "gear" -> {
                // Eight short teeth around a ring with a center hole.
                for (i in 0 until 8) {
                    val a = Math.PI * i / 4
                    val c = kotlin.math.cos(a).toFloat(); val sn = kotlin.math.sin(a).toFloat()
                    canvas.drawLine(
                        x(0.5f + 0.30f * c), y(0.5f + 0.30f * sn),
                        x(0.5f + 0.43f * c), y(0.5f + 0.43f * sn), stroke
                    )
                }
                canvas.drawCircle(x(0.5f), y(0.5f), s * 0.30f, stroke)
                canvas.drawCircle(x(0.5f), y(0.5f), s * 0.12f, stroke)
            }
            "info" -> {
                canvas.drawCircle(x(0.5f), y(0.5f), s * 0.38f, stroke)
                canvas.drawCircle(x(0.5f), y(0.32f), s * 0.05f, fill)
                canvas.drawLine(x(0.5f), y(0.46f), x(0.5f), y(0.72f), stroke)
            }
            "check" -> {
                val p = cachedPath.apply {
                    reset()
                    moveTo(x(0.16f), y(0.54f)); lineTo(x(0.42f), y(0.80f)); lineTo(x(0.86f), y(0.22f))
                }
                canvas.drawPath(p, stroke)
            }
            "dice" -> {
                canvas.drawRoundRect(cachedRect.apply { set(x(0.14f), y(0.14f), x(0.86f), y(0.86f)) }, s * 0.16f, s * 0.16f, stroke)
                for (fx in DICE_POINTS) {
                    canvas.drawCircle(x(fx.first), y(fx.second), s * 0.055f, fill)
                }
            }
            else -> canvas.drawCircle(x(0.5f), y(0.5f), s * 0.30f, stroke)
        }
    }

    private companion object {
        /** Titik mata dadu ikon dice. */
        val DICE_POINTS = arrayOf(
            0.34f to 0.34f, 0.66f to 0.34f, 0.5f to 0.5f,
            0.34f to 0.66f, 0.66f to 0.66f
        )
    }
}

/**
 * Overlay foto tampilan tema lama yang dihapus melingkar membesar dari
 * satu titik (tombol switch tema di kanan atas), sehingga tema baru di
 * bawahnya terlihat menyebar dari titik itu ke seluruh layar. Penghapusan
 * memakai lingkaran tembus pandang (PorterDuff CLEAR) pada salinan bitmap
 * yang bisa diubah; cara ini arahnya benar-benar dari titik asal,
 * berbeda dengan circular reveal biasa pada overlay lama yang justru
 * memperlihatkan tema baru dari sudut terjauh lebih dulu.
 *
 * @param context konteks activity pemilik overlay.
 * @param snapshot foto tampilan lama; kepemilikannya pindah ke overlay
 *   ini dan dibebaskan lewat [release].
 */
class ThemeRevealOverlay(context: Context, snapshot: Bitmap) : ImageView(context) {
    private val bitmap: Bitmap =
        snapshot.copy(Bitmap.Config.ARGB_8888, true) ?: snapshot
    private val bitmapCanvas = Canvas(bitmap)
    private val eraser = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
    }

    init {
        if (bitmap !== snapshot) snapshot.recycle()
        setImageBitmap(bitmap)
        scaleType = ScaleType.FIT_XY
        isClickable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /**
     * Hapus lingkaran berjari-jari [radiusPx] berpusat di titik asal
     * animasi; koordinat dalam piksel overlay dipetakan ke piksel bitmap.
     *
     * @param centerXPx titik asal x dalam koordinat overlay.
     * @param centerYPx titik asal y dalam koordinat overlay.
     * @param radiusPx jari-jari lingkaran penghapus saat ini.
     */
    fun eraseCircle(centerXPx: Float, centerYPx: Float, radiusPx: Float) {
        if (width <= 0 || height <= 0 || radiusPx <= 0f) return
        val scaleX = bitmap.width.toFloat() / width
        val scaleY = bitmap.height.toFloat() / height
        bitmapCanvas.drawCircle(
            centerXPx * scaleX,
            centerYPx * scaleY,
            radiusPx * maxOf(scaleX, scaleY),
            eraser
        )
        invalidate()
    }

    /** Bebaskan bitmap overlay sesudah animasi selesai/dibatalkan. */
    fun release() {
        setImageBitmap(null)
        if (!bitmap.isRecycled) bitmap.recycle()
    }
}
