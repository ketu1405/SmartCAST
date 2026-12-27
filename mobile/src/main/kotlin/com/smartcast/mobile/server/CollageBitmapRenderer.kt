package com.smartcast.mobile.server

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import android.util.LruCache
import com.smartcast.protocol.CollageFrameStyle
import com.smartcast.protocol.SlideshowConfig
import com.smartcast.protocol.collage.CollageTile
import com.smartcast.protocol.collage.CompiledSlide
import com.smartcast.protocol.collage.SlideLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Renders 2-up / 3-up portrait collages, ambient blurred single portraits, and landscape
 * slides straight to crisp 1920x1080 JPEGs on `:mobile` for DLNA / UPnP Smart TVs
 * (Samsung, LG, Sony, Jio) that don't have our companion `:tv` app installed.
 */
class CollageBitmapRenderer(private val context: Context) {

    // Bounded ~10 MB LRU cache of already-encoded slide JPEGs for snappy DLNA switches
    private val cache = object : LruCache<String, ByteArray>(10 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ByteArray): Int = value.size
    }

    suspend fun renderSlideJpeg(
        slide: CompiledSlide,
        config: SlideshowConfig,
        uriLookup: (String) -> Uri?,
        width: Int = DEFAULT_WIDTH,
        height: Int = DEFAULT_HEIGHT,
        quality: Int = 88
    ): ByteArray? = withContext(Dispatchers.Default) {
        val key = buildCacheKey(slide, config, width, height)
        cache.get(key)?.let { return@withContext it }

        val canvasBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(canvasBitmap)

        try {
            when (slide.layout) {
                SlideLayout.SINGLE_LANDSCAPE -> {
                    val tile = slide.tiles.firstOrNull() ?: return@withContext null
                    val uri = uriLookup(tile.item.id) ?: return@withContext null
                    drawSingleLandscape(canvas, uri, tile, width, height)
                }

                SlideLayout.SINGLE_AMBIENT_PORTRAIT -> {
                    val tile = slide.tiles.firstOrNull() ?: return@withContext null
                    val uri = uriLookup(tile.item.id) ?: return@withContext null
                    drawAmbientPortrait(canvas, uri, tile, config.collageFrameStyle, width, height)
                }

                SlideLayout.COLLAGE_2_UP, SlideLayout.COLLAGE_3_UP -> {
                    drawPortraitCollage(canvas, slide.tiles, uriLookup, config.collageFrameStyle, width, height)
                }

                SlideLayout.SINGLE_VIDEO -> return@withContext null
            }

            val bytes = ByteArrayOutputStream(256 * 1024).use { out ->
                canvasBitmap.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(70, 94), out)
                out.toByteArray()
            }
            cache.put(key, bytes)
            bytes
        } finally {
            if (!canvasBitmap.isRecycled) canvasBitmap.recycle()
        }
    }

    fun clearCache() {
        cache.evictAll()
    }

    private fun buildCacheKey(slide: CompiledSlide, config: SlideshowConfig, w: Int, h: Int): String {
        val ids = slide.tiles.joinToString(",") { "${it.item.id}:${it.focalPointX}:${it.focalPointY}" }
        return "${slide.layout}_${config.collageFrameStyle}_${w}x${h}_$ids"
    }

    private fun drawSingleLandscape(
        canvas: Canvas,
        uri: Uri,
        tile: CollageTile,
        w: Int,
        h: Int
    ) {
        canvas.drawColor(Color.rgb(8, 10, 15))
        val bmp = decodeScaledBitmap(uri, w, h) ?: return
        try {
            val dest = RectF(0f, 0f, w.toFloat(), h.toFloat())
            drawFitInside(canvas, bmp, dest)
        } finally {
            if (!bmp.isRecycled) bmp.recycle()
        }
    }

    private fun drawAmbientPortrait(
        canvas: Canvas,
        uri: Uri,
        tile: CollageTile,
        frameStyle: CollageFrameStyle,
        w: Int,
        h: Int
    ) {
        canvas.drawColor(Color.rgb(8, 10, 15))
        val bmp = decodeScaledBitmap(uri, w, h) ?: return
        try {
            // Soft blurred parallax backdrop (zero black bars)
            val blurred = createBlurredBackdrop(bmp)
            val fullRect = RectF(0f, 0f, w.toFloat(), h.toFloat())
            drawCenterCropFocal(canvas, blurred, fullRect, 0.5f, 0.5f)
            if (!blurred.isRecycled) blurred.recycle()

            // Dark radial cinema scrim
            val scrimPaint = Paint().apply {
                shader = RadialGradient(
                    w / 2f, h / 2f, max(w, h) * 0.65f,
                    Color.argb(90, 8, 10, 15),
                    Color.argb(195, 8, 10, 15),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(fullRect, scrimPaint)

            // Crisp foreground portrait
            val padV = when (frameStyle) {
                CollageFrameStyle.CLEAN -> 36f
                CollageFrameStyle.SCRAPBOOK -> 48f
                CollageFrameStyle.BORDERLESS -> 0f
            }
            val availH = h - padV * 2f
            val aspect = bmp.width.toFloat() / bmp.height.coerceAtLeast(1)
            val targetW = min(w.toFloat(), availH * aspect)
            val left = (w - targetW) / 2f
            val rect = RectF(left, padV, left + targetW, padV + availH)
            drawFramedBitmap(canvas, bmp, rect, frameStyle, tiltDeg = if (frameStyle == CollageFrameStyle.SCRAPBOOK) 1.0f else 0f, dateMs = tile.item.dateTakenEpochMs, focalX = tile.focalPointX, focalY = tile.focalPointY)
        } finally {
            if (!bmp.isRecycled) bmp.recycle()
        }
    }

    private fun drawPortraitCollage(
        canvas: Canvas,
        tiles: List<CollageTile>,
        uriLookup: (String) -> Uri?,
        frameStyle: CollageFrameStyle,
        w: Int,
        h: Int
    ) {
        val bgPaint = Paint().apply {
            shader = if (frameStyle == CollageFrameStyle.CLEAN) {
                LinearGradient(
                    0f, 0f, w.toFloat(), h.toFloat(),
                    intArrayOf(Color.rgb(11, 14, 23), Color.rgb(19, 25, 42), Color.rgb(11, 14, 23)),
                    null,
                    Shader.TileMode.CLAMP
                )
            } else {
                LinearGradient(
                    0f, 0f, w.toFloat(), h.toFloat(),
                    Color.rgb(8, 10, 15), Color.rgb(13, 17, 27),
                    Shader.TileMode.CLAMP
                )
            }
        }
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), bgPaint)

        val outerPad = when (frameStyle) {
            CollageFrameStyle.CLEAN -> 36f
            CollageFrameStyle.SCRAPBOOK -> 46f
            CollageFrameStyle.BORDERLESS -> 0f
        }
        val gutter = when (frameStyle) {
            CollageFrameStyle.CLEAN -> 18f
            CollageFrameStyle.SCRAPBOOK -> 32f
            CollageFrameStyle.BORDERLESS -> 3f
        }

        val count = tiles.size.coerceAtLeast(1)
        val totalGutter = gutter * (count - 1)
        val slotW = (w - outerPad * 2f - totalGutter) / count
        val slotH = h - outerPad * 2f

        tiles.forEachIndexed { idx, tile ->
            val uri = uriLookup(tile.item.id) ?: return@forEachIndexed
            val bmp = decodeScaledBitmap(uri, (slotW * 1.15f).roundToInt(), (slotH * 1.15f).roundToInt()) ?: return@forEachIndexed
            try {
                val left = outerPad + idx * (slotW + gutter)
                val rect = RectF(left, outerPad, left + slotW, outerPad + slotH)
                val tilt = if (frameStyle == CollageFrameStyle.SCRAPBOOK) {
                    if (idx % 2 == 0) -1.5f else 1.5f
                } else {
                    0f
                }
                drawFramedBitmap(
                    canvas = canvas,
                    bmp = bmp,
                    rect = rect,
                    frameStyle = frameStyle,
                    tiltDeg = tilt,
                    dateMs = tile.item.dateTakenEpochMs,
                    focalX = tile.focalPointX,
                    focalY = tile.focalPointY
                )
            } finally {
                if (!bmp.isRecycled) bmp.recycle()
            }
        }
    }

    private fun drawFramedBitmap(
        canvas: Canvas,
        bmp: Bitmap,
        rect: RectF,
        frameStyle: CollageFrameStyle,
        tiltDeg: Float,
        dateMs: Long,
        focalX: Float,
        focalY: Float
    ) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.save()
        if (tiltDeg != 0f) {
            canvas.rotate(tiltDeg, rect.centerX(), rect.centerY())
        }

        when (frameStyle) {
            CollageFrameStyle.CLEAN -> {
                val radius = 16f
                val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(120, 0, 0, 0)
                }
                canvas.drawRoundRect(RectF(rect.left + 4f, rect.top + 8f, rect.right + 4f, rect.bottom + 8f), radius, radius, shadowPaint)
                val clipPath = Path().apply { addRoundRect(rect, radius, radius, Path.Direction.CW) }
                canvas.save()
                canvas.clipPath(clipPath)
                drawCenterCropFocal(canvas, bmp, rect, focalX, focalY, paint)
                canvas.restore()
            }

            CollageFrameStyle.SCRAPBOOK -> {
                val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(145, 0, 0, 0)
                }
                canvas.drawRoundRect(RectF(rect.left + 6f, rect.top + 12f, rect.right + 6f, rect.bottom + 12f), 8f, 8f, shadowPaint)
                val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.rgb(246, 242, 234)
                }
                canvas.drawRoundRect(rect, 8f, 8f, framePaint)

                val borderSide = 16f
                val borderTop = 16f
                val borderBottom = 56f
                val photoRect = RectF(
                    rect.left + borderSide,
                    rect.top + borderTop,
                    rect.right - borderSide,
                    rect.bottom - borderBottom
                )
                drawCenterCropFocal(canvas, bmp, photoRect, focalX, focalY, paint)

                if (dateMs > 0L) {
                    val label = SimpleDateFormat("MMM d, yyyy", Locale.getDefault()).format(Date(dateMs))
                    val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.rgb(74, 74, 82)
                        textSize = 24f
                        textAlign = Paint.Align.CENTER
                        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
                    }
                    canvas.drawText(label, rect.centerX(), rect.bottom - 20f, textPaint)
                }
            }

            CollageFrameStyle.BORDERLESS -> {
                drawCenterCropFocal(canvas, bmp, rect, focalX, focalY, paint)
            }
        }
        canvas.restore()
    }

    private fun drawCenterCropFocal(
        canvas: Canvas,
        bmp: Bitmap,
        dest: RectF,
        focalX: Float,
        focalY: Float,
        paint: Paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    ) {
        val bw = bmp.width.toFloat()
        val bh = bmp.height.toFloat()
        val dstAspect = dest.width() / dest.height().coerceAtLeast(1f)
        val srcAspect = bw / bh.coerceAtLeast(1f)

        val srcRect = if (srcAspect > dstAspect) {
            val cropW = bh * dstAspect
            val centerX = (focalX.coerceIn(0f, 1f) * bw)
            val left = (centerX - cropW / 2f).coerceIn(0f, (bw - cropW).coerceAtLeast(0f))
            Rect(left.roundToInt(), 0, (left + cropW).roundToInt(), bmp.height)
        } else {
            val cropH = bw / dstAspect
            val centerY = (focalY.coerceIn(0f, 1f) * bh)
            val top = (centerY - cropH / 2f).coerceIn(0f, (bh - cropH).coerceAtLeast(0f))
            Rect(0, top.roundToInt(), bmp.width, (top + cropH).roundToInt())
        }
        canvas.drawBitmap(bmp, srcRect, dest, paint)
    }

    private fun drawFitInside(canvas: Canvas, bmp: Bitmap, dest: RectF) {
        val scale = min(dest.width() / bmp.width, dest.height() / bmp.height)
        val drawW = bmp.width * scale
        val drawH = bmp.height * scale
        val left = dest.left + (dest.width() - drawW) / 2f
        val top = dest.top + (dest.height() - drawH) / 2f
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(bmp, null, RectF(left, top, left + drawW, top + drawH), paint)
    }

    private fun decodeScaledBitmap(uri: Uri, maxW: Int, maxH: Int): Bitmap? {
        return runCatching {
            val source = ImageDecoder.createSource(context.contentResolver, uri)
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val srcW = info.size.width.coerceAtLeast(1)
                val srcH = info.size.height.coerceAtLeast(1)
                val scale = min(1f, min(maxW.toFloat() / srcW, maxH.toFloat() / srcH))
                if (scale < 1f) {
                    val tw = (srcW * scale).roundToInt().coerceAtLeast(1)
                    val th = (srcH * scale).roundToInt().coerceAtLeast(1)
                    decoder.setTargetSize(tw, th)
                }
            }
        }.getOrNull()
    }

    private fun createBlurredBackdrop(source: Bitmap): Bitmap {
        val w = 64
        val h = 36
        val scaled = Bitmap.createScaledBitmap(source, w, h, true)
        val src = IntArray(w * h)
        val tmp = IntArray(w * h)
        scaled.getPixels(src, 0, w, 0, 0, w, h)
        val radius = 3
        val win = radius * 2 + 1
        repeat(2) {
            for (y in 0 until h) {
                val off = y * w
                var rs = 0; var gs = 0; var bs = 0
                for (x in -radius..radius) {
                    val p = src[off + min(w - 1, max(0, x))]
                    rs += (p shr 16) and 0xFF; gs += (p shr 8) and 0xFF; bs += p and 0xFF
                }
                for (x in 0 until w) {
                    tmp[off + x] = (0xFF shl 24) or ((rs / win) shl 16) or ((gs / win) shl 8) or (bs / win)
                    val o = src[off + max(0, x - radius)]
                    val n = src[off + min(w - 1, x + radius + 1)]
                    rs += ((n shr 16) and 0xFF) - ((o shr 16) and 0xFF)
                    gs += ((n shr 8) and 0xFF) - ((o shr 8) and 0xFF)
                    bs += (n and 0xFF) - (o and 0xFF)
                }
            }
            for (x in 0 until w) {
                var rs = 0; var gs = 0; var bs = 0
                for (y in -radius..radius) {
                    val p = tmp[min(h - 1, max(0, y)) * w + x]
                    rs += (p shr 16) and 0xFF; gs += (p shr 8) and 0xFF; bs += p and 0xFF
                }
                for (y in 0 until h) {
                    src[y * w + x] = (0xFF shl 24) or ((rs / win) shl 16) or ((gs / win) shl 8) or (bs / win)
                    val o = tmp[max(0, y - radius) * w + x]
                    val n = tmp[min(h - 1, y + radius + 1) * w + x]
                    rs += ((n shr 16) and 0xFF) - ((o shr 16) and 0xFF)
                    gs += ((n shr 8) and 0xFF) - ((o shr 8) and 0xFF)
                    bs += (n and 0xFF) - (o and 0xFF)
                }
            }
        }
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(src, 0, w, 0, 0, w, h)
        if (scaled !== source && !scaled.isRecycled) scaled.recycle()
        return out
    }

    companion object {
        const val DEFAULT_WIDTH = 1920
        const val DEFAULT_HEIGHT = 1080
    }
}
