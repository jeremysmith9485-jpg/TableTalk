package com.tabletalk.app.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.media.ExifInterface
import android.net.Uri
import android.provider.OpenableColumns
import com.tabletalk.app.model.ScannerQueueItem
import com.tabletalk.app.model.SheetQuadDefaults
import com.tabletalk.app.network.VideoFrameSnapshot
import com.tabletalk.app.vision.AspectRatioPreset
import com.tabletalk.app.vision.DocumentEnhanceMode
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Decodes photos (with EXIF orientation correction + safe OOM downsampling) and multi-page
 * PDFs via Android's built-in [PdfRenderer] into upright [ScannerQueueItem] frames.
 */
object SheetImporter {
    private const val MAX_PHOTO_DIM = 2048
    private const val MAX_PDF_DIM = 1600
    private const val MAX_PDF_PAGES = 20

    fun importUris(context: Context, uris: List<Uri>): List<ScannerQueueItem> {
        val resolver = context.contentResolver
        val results = ArrayList<ScannerQueueItem>()
        for (uri in uris) {
            val displayName = resolveDisplayName(context, uri)
            val mimeType = resolver.getType(uri).orEmpty().lowercase()
            val isPdf = mimeType == "application/pdf" || displayName.lowercase().endsWith(".pdf")
            if (isPdf) {
                results.addAll(importPdf(context, uri, displayName))
            } else {
                importPhoto(context, uri, displayName)?.let(results::add)
            }
        }
        return results
    }

    private fun importPdf(
        context: Context,
        uri: Uri,
        baseName: String,
    ): List<ScannerQueueItem> {
        val out = ArrayList<ScannerQueueItem>()
        val cleanName = baseName.removeSuffix(".pdf").removeSuffix(".PDF").ifBlank { "Sheet PDF" }
        runCatching {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    val pageCount = renderer.pageCount.coerceAtMost(MAX_PDF_PAGES)
                    for (idx in 0 until pageCount) {
                        renderer.openPage(idx).use { page ->
                            val srcW = max(1, page.width)
                            val srcH = max(1, page.height)
                            val scale = minOf(
                                MAX_PDF_DIM.toFloat() / max(srcW, srcH).toFloat(),
                                2.25f,
                            ).coerceAtLeast(1f)
                            val dstW = (srcW * scale).roundToInt().coerceAtLeast(64)
                            val dstH = (srcH * scale).roundToInt().coerceAtLeast(64)

                            val bmp = Bitmap.createBitmap(dstW, dstH, Bitmap.Config.ARGB_8888)
                            try {
                                Canvas(bmp).drawColor(Color.WHITE)
                                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                val snapshot = bitmapToSnapshot("pdf_${idx + 1}", bmp)
                                out.add(
                                    ScannerQueueItem(
                                        label = "$cleanName · Page ${idx + 1}",
                                        frame = snapshot,
                                        defaultCorners = SheetQuadDefaults.FULL_FRAME,
                                        defaultEnhanceMode = DocumentEnhanceMode.ORIGINAL,
                                        defaultAspectPreset = if (dstH >= dstW) {
                                            AspectRatioPreset.LETTER_PORTRAIT
                                        } else {
                                            AspectRatioPreset.FREE
                                        },
                                    ),
                                )
                            } finally {
                                bmp.recycle()
                            }
                        }
                    }
                }
            }
        }
        return out
    }

    private fun importPhoto(
        context: Context,
        uri: Uri,
        displayName: String,
    ): ScannerQueueItem? {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching {
            resolver.openInputStream(uri)?.use { input ->
                BitmapFactory.decodeStream(input, null, bounds)
            }
        }
        val origW = bounds.outWidth
        val origH = bounds.outHeight
        if (origW <= 0 || origH <= 0) return null

        var sampleSize = 1
        while (max(origW / sampleSize, origH / sampleSize) > MAX_PHOTO_DIM) {
            sampleSize *= 2
        }

        val exifOrientation = runCatching {
            resolver.openInputStream(uri)?.use { input ->
                ExifInterface(input).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL,
                )
            } ?: ExifInterface.ORIENTATION_NORMAL
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        val decoded = runCatching {
            resolver.openInputStream(uri)?.use { input ->
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                BitmapFactory.decodeStream(input, null, opts)
            }
        }.getOrNull() ?: return null

        val oriented = applyExifOrientation(decoded, exifOrientation)
        if (oriented !== decoded) decoded.recycle()

        return try {
            val cleanLabel = displayName.substringBeforeLast('.').ifBlank { "Scanned Photo" }
            ScannerQueueItem(
                label = cleanLabel,
                frame = bitmapToSnapshot("photo", oriented),
                defaultCorners = SheetQuadDefaults.INSET_SHEET,
                defaultEnhanceMode = DocumentEnhanceMode.CLEAN_PAPER,
                defaultAspectPreset = AspectRatioPreset.LETTER_PORTRAIT,
            )
        } finally {
            oriented.recycle()
        }
    }

    private fun applyExifOrientation(src: Bitmap, orientation: Int): Bitmap {
        val m = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.preScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.preScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                m.postRotate(90f)
                m.preScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                m.postRotate(270f)
                m.preScale(-1f, 1f)
            }
            else -> return src
        }
        return runCatching {
            Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
        }.getOrDefault(src)
    }

    private fun bitmapToSnapshot(peerId: String, bmp: Bitmap): VideoFrameSnapshot {
        val argbBmp = if (bmp.config == Bitmap.Config.ARGB_8888) bmp else bmp.copy(Bitmap.Config.ARGB_8888, false)
        val pixels = IntArray(argbBmp.width * argbBmp.height)
        argbBmp.getPixels(pixels, 0, argbBmp.width, 0, 0, argbBmp.width, argbBmp.height)
        val w = argbBmp.width
        val h = argbBmp.height
        if (argbBmp !== bmp) argbBmp.recycle()
        return VideoFrameSnapshot(
            peerId = peerId,
            width = w,
            height = h,
            argbPixels = pixels,
            timestampMs = System.currentTimeMillis(),
        )
    }

    private fun resolveDisplayName(context: Context, uri: Uri): String {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        val value = cursor.getString(idx)
                        if (!value.isNullOrBlank()) return value
                    }
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/').orEmpty().ifBlank { "Sheet" }
    }
}
