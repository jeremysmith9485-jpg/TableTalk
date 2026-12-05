package com.tabletalk.desktop.data

import com.tabletalk.app.model.ScannerQueueItem
import com.tabletalk.app.model.SheetQuadDefaults
import com.tabletalk.app.network.VideoFrameSnapshot
import com.tabletalk.app.vision.AspectRatioPreset
import com.tabletalk.app.vision.DocumentEnhanceMode
import org.apache.pdfbox.Loader
import org.apache.pdfbox.rendering.PDFRenderer
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Decodes photos (ImageIO) and multi-page PDFs (Apache PDFBox) on Windows/Linux Desktop
 * into upright [ScannerQueueItem] frames ready for keystone adjustment & cleanup.
 */
object DesktopSheetImporter {
    private const val MAX_PHOTO_DIM = 2048
    private const val MAX_PDF_DIM = 1600
    private const val MAX_PDF_PAGES = 20

    fun importFiles(files: List<File>): List<ScannerQueueItem> {
        val results = ArrayList<ScannerQueueItem>()
        for (file in files) {
            if (!file.exists() || !file.isFile) continue
            if (file.extension.equals("pdf", ignoreCase = true)) {
                results.addAll(importPdf(file))
            } else {
                importImage(file)?.let(results::add)
            }
        }
        return results
    }

    private fun importPdf(file: File): List<ScannerQueueItem> {
        val out = ArrayList<ScannerQueueItem>()
        val baseName = file.nameWithoutExtension.ifBlank { "Sheet PDF" }
        runCatching {
            Loader.loadPDF(file).use { doc ->
                val renderer = PDFRenderer(doc)
                val count = doc.numberOfPages.coerceAtMost(MAX_PDF_PAGES)
                for (i in 0 until count) {
                    val rendered = renderer.renderImageWithDPI(i, 150f)
                    val scaled = scaleDownToMaxDim(rendered, MAX_PDF_DIM)
                    val snap = bufferedImageToSnapshot("pdf_${i + 1}", scaled)
                    out.add(
                        ScannerQueueItem(
                            label = "$baseName · Page ${i + 1}",
                            frame = snap,
                            defaultCorners = SheetQuadDefaults.FULL_FRAME,
                            defaultEnhanceMode = DocumentEnhanceMode.ORIGINAL,
                            defaultAspectPreset = if (scaled.height >= scaled.width) {
                                AspectRatioPreset.LETTER_PORTRAIT
                            } else {
                                AspectRatioPreset.FREE
                            },
                        ),
                    )
                }
            }
        }
        return out
    }

    private fun importImage(file: File): ScannerQueueItem? {
        val img = runCatching { ImageIO.read(file) }.getOrNull() ?: return null
        val scaled = scaleDownToMaxDim(img, MAX_PHOTO_DIM)
        val snap = bufferedImageToSnapshot("photo", scaled)
        return ScannerQueueItem(
            label = file.nameWithoutExtension.ifBlank { "Scanned Photo" },
            frame = snap,
            defaultCorners = SheetQuadDefaults.INSET_SHEET,
            defaultEnhanceMode = DocumentEnhanceMode.CLEAN_PAPER,
            defaultAspectPreset = AspectRatioPreset.LETTER_PORTRAIT,
        )
    }

    private fun scaleDownToMaxDim(src: BufferedImage, maxDim: Int): BufferedImage {
        val w = max(1, src.width)
        val h = max(1, src.height)
        val curMax = max(w, h)
        if (curMax <= maxDim && src.type == BufferedImage.TYPE_INT_ARGB) {
            return src
        }
        val ratio = if (curMax > maxDim) maxDim.toFloat() / curMax.toFloat() else 1f
        val dstW = (w * ratio).roundToInt().coerceAtLeast(1)
        val dstH = (h * ratio).roundToInt().coerceAtLeast(1)
        val dst = BufferedImage(dstW, dstH, BufferedImage.TYPE_INT_ARGB)
        val g = dst.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            g.drawImage(src, 0, 0, dstW, dstH, null)
        } finally {
            g.dispose()
        }
        return dst
    }

    private fun bufferedImageToSnapshot(peerId: String, img: BufferedImage): VideoFrameSnapshot {
        val w = img.width
        val h = img.height
        val pixels = IntArray(w * h)
        img.getRGB(0, 0, w, h, pixels, 0, w)
        return VideoFrameSnapshot(
            peerId = peerId,
            width = w,
            height = h,
            argbPixels = pixels,
            timestampMs = System.currentTimeMillis(),
        )
    }
}
