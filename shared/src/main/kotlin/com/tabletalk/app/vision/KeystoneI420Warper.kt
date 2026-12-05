package com.tabletalk.app.vision

import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Thread-safe cached-LUT Q8 bilinear I420 perspective warper for live `1080p @ 15-24 fps`
 * overhead map streaming. Caches source/destination index LUTs by `(rawW, rawH, rotation, quad,
 * aspect, quarterTurns, maxDim)` so steady-state frames incur zero geometry recomputation.
 */
class KeystoneI420Warper {

    data class OutputGeometry(
        val width: Int,
        val height: Int,
        val warp: WarpGeometry,
    )

    private data class CacheKey(
        val rawW: Int,
        val rawH: Int,
        val rotDeg: Int,
        val corners: QuadCorners,
        val aspectPreset: AspectRatioPreset,
        val quarterTurns: Int,
        val targetMaxDim: Int,
    )

    private class CachedLut(
        val key: CacheKey,
        val rawW: Int,
        val rawH: Int,
        val outW: Int,
        val outH: Int,
        val geom: OutputGeometry,
        val yIdx: IntArray,
        val yFx: IntArray,
        val yFy: IntArray,
        val uvIdx: IntArray,
        val uvFx: IntArray,
        val uvFy: IntArray,
    )

    private val lock = Any()
    private var cachedLut: CachedLut? = null
    private var scratchY = ByteArray(0)
    private var scratchU = ByteArray(0)
    private var scratchV = ByteArray(0)

    fun resolveOutputGeometry(
        rawSrcWidth: Int,
        rawSrcHeight: Int,
        srcRotationDeg: Int,
        config: MapCamCalibrationConfig,
    ): OutputGeometry {
        val safeW = max(16, rawSrcWidth)
        val safeH = max(16, rawSrcHeight)
        val rot = normalizeRot(srcRotationDeg)
        val dispW = if (rot == 90 || rot == 270) safeH else safeW
        val dispH = if (rot == 90 || rot == 270) safeW else safeH
        val clampedCfg = config.clamped()
        val rawWarp = HomographySolver.solveRectification(
            cornersNormalized = clampedCfg.corners,
            srcWidth = dispW,
            srcHeight = dispH,
            targetMaxDim = clampedCfg.targetMaxDim,
            aspectPreset = clampedCfg.aspectPreset,
            quarterTurns = clampedCfg.quarterTurns,
        )
        val evenW = max(16, rawWarp.outWidth and 1.inv())
        val evenH = max(16, rawWarp.outHeight and 1.inv())
        val adjustedWarp = if (evenW == rawWarp.outWidth && evenH == rawWarp.outHeight) {
            rawWarp
        } else {
            val srcPx = rawWarp.clampedCorners.toPixelSpace(dispW, dispH).asList()
            val dstList = QuadCorners(
                topLeft = Point2f(0f, 0f),
                topRight = Point2f((evenW - 1).toFloat(), 0f),
                bottomRight = Point2f((evenW - 1).toFloat(), (evenH - 1).toFloat()),
                bottomLeft = Point2f(0f, (evenH - 1).toFloat()),
            ).rotated90(clampedCfg.quarterTurns).asList()
            val srcToDst = HomographySolver.solve(srcPx, dstList) ?: rawWarp.srcToDst
            val dstToSrc = HomographySolver.solve(dstList, srcPx) ?: rawWarp.dstToSrc
            WarpGeometry(
                srcToDst = srcToDst,
                dstToSrc = dstToSrc,
                clampedCorners = rawWarp.clampedCorners,
                outWidth = evenW,
                outHeight = evenH,
            )
        }
        return OutputGeometry(width = evenW, height = evenH, warp = adjustedWarp)
    }

    fun warpI420(
        srcWidth: Int,
        srcHeight: Int,
        srcY: ByteBuffer,
        srcStrideY: Int,
        srcU: ByteBuffer,
        srcStrideU: Int,
        srcV: ByteBuffer,
        srcStrideV: Int,
        srcRotationDeg: Int,
        config: MapCamCalibrationConfig,
        dstY: ByteBuffer,
        dstStrideY: Int,
        dstU: ByteBuffer,
        dstStrideU: Int,
        dstV: ByteBuffer,
        dstStrideV: Int,
    ): OutputGeometry {
        synchronized(lock) {
            val lut = getOrBuildLutLocked(srcWidth, srcHeight, srcRotationDeg, config)
            val cw = (lut.rawW + 1) / 2
            val ch = (lut.rawH + 1) / 2

            copyPlane(srcY, srcStrideY, lut.rawW, lut.rawH, 0)
            copyPlane(srcU, srcStrideU, cw, ch, 1)
            copyPlane(srcV, srcStrideV, cw, ch, 2)

            val outW = lut.outW
            val outH = lut.outH
            val yPlane = scratchY
            val uPlane = scratchU
            val vPlane = scratchV
            val rawW = lut.rawW

            dstY.clear()
            for (y in 0 until outH) {
                val dstRow = y * dstStrideY
                val lutRow = y * outW
                for (x in 0 until outW) {
                    val li = lutRow + x
                    val idx00 = lut.yIdx[li]
                    if (idx00 < 0) {
                        dstY.put(dstRow + x, 16.toByte())
                        continue
                    }
                    val fx = lut.yFx[li]
                    val fy = lut.yFy[li]
                    val wx0 = 256 - fx
                    val wy0 = 256 - fy
                    val idx01 = idx00 + rawW

                    val p00 = yPlane[idx00].toInt() and 0xFF
                    val p10 = yPlane[idx00 + 1].toInt() and 0xFF
                    val p01 = yPlane[idx01].toInt() and 0xFF
                    val p11 = yPlane[idx01 + 1].toInt() and 0xFF
                    val v = ((p00 * wx0 + p10 * fx) * wy0 + (p01 * wx0 + p11 * fx) * fy + 32768) ushr 16
                    dstY.put(dstRow + x, v.coerceIn(0, 255).toByte())
                }
            }

            val outHalfW = outW / 2
            val outHalfH = outH / 2
            dstU.clear()
            dstV.clear()
            for (y in 0 until outHalfH) {
                val dstRowU = y * dstStrideU
                val dstRowV = y * dstStrideV
                val lutRow = y * outHalfW
                for (x in 0 until outHalfW) {
                    val li = lutRow + x
                    val idx00 = lut.uvIdx[li]
                    if (idx00 < 0) {
                        dstU.put(dstRowU + x, 128.toByte())
                        dstV.put(dstRowV + x, 128.toByte())
                        continue
                    }
                    val fx = lut.uvFx[li]
                    val fy = lut.uvFy[li]
                    val wx0 = 256 - fx
                    val wy0 = 256 - fy
                    val idx01 = idx00 + cw

                    val u00 = uPlane[idx00].toInt() and 0xFF
                    val u10 = uPlane[idx00 + 1].toInt() and 0xFF
                    val u01 = uPlane[idx01].toInt() and 0xFF
                    val u11 = uPlane[idx01 + 1].toInt() and 0xFF
                    val uOut = ((u00 * wx0 + u10 * fx) * wy0 + (u01 * wx0 + u11 * fx) * fy + 32768) ushr 16
                    dstU.put(dstRowU + x, uOut.coerceIn(0, 255).toByte())

                    val v00 = vPlane[idx00].toInt() and 0xFF
                    val v10 = vPlane[idx00 + 1].toInt() and 0xFF
                    val v01 = vPlane[idx01].toInt() and 0xFF
                    val v11 = vPlane[idx01 + 1].toInt() and 0xFF
                    val vOut = ((v00 * wx0 + v10 * fx) * wy0 + (v01 * wx0 + v11 * fx) * fy + 32768) ushr 16
                    dstV.put(dstRowV + x, vOut.coerceIn(0, 255).toByte())
                }
            }
            return lut.geom
        }
    }

    private fun copyPlane(src: ByteBuffer, srcStride: Int, width: Int, height: Int, planeSlot: Int) {
        val needed = width * height
        val dst = when (planeSlot) {
            0 -> {
                if (scratchY.size < needed) scratchY = ByteArray(needed)
                scratchY
            }
            1 -> {
                if (scratchU.size < needed) scratchU = ByteArray(needed)
                scratchU
            }
            else -> {
                if (scratchV.size < needed) scratchV = ByteArray(needed)
                scratchV
            }
        }
        val dup = src.duplicate()
        val limit = dup.limit()
        if (srcStride == width && limit >= needed) {
            dup.position(0)
            dup.get(dst, 0, needed)
            return
        }
        for (row in 0 until height) {
            val rowOff = row * srcStride
            if (rowOff + width <= limit) {
                dup.position(rowOff)
                dup.get(dst, row * width, width)
            }
        }
    }

    private fun getOrBuildLutLocked(
        srcWidth: Int,
        srcHeight: Int,
        srcRotationDeg: Int,
        config: MapCamCalibrationConfig,
    ): CachedLut {
        val rot = normalizeRot(srcRotationDeg)
        val clamped = config.clamped()
        val key = CacheKey(
            rawW = max(16, srcWidth),
            rawH = max(16, srcHeight),
            rotDeg = rot,
            corners = clamped.corners,
            aspectPreset = clamped.aspectPreset,
            quarterTurns = clamped.quarterTurns,
            targetMaxDim = clamped.targetMaxDim,
        )
        val existing = cachedLut
        if (existing != null && existing.key == key) {
            return existing
        }

        val geom = resolveOutputGeometry(key.rawW, key.rawH, rot, clamped)
        val outW = geom.width
        val outH = geom.height
        val rawW = key.rawW
        val rawH = key.rawH
        val dispW = if (rot == 90 || rot == 270) rawH else rawW
        val dispH = if (rot == 90 || rot == 270) rawW else rawH
        val dispMaxX = (dispW - 1).toFloat()
        val dispMaxY = (dispH - 1).toFloat()
        val rawMaxX = (rawW - 1.001f)
        val rawMaxY = (rawH - 1.001f)

        val h = geom.warp.dstToSrc.m
        val h0 = h[0]; val h1 = h[1]; val h2 = h[2]
        val h3 = h[3]; val h4 = h[4]; val h5 = h[5]
        val h6 = h[6]; val h7 = h[7]; val h8 = h[8]

        val yCount = outW * outH
        val yIdx = IntArray(yCount) { -1 }
        val yFx = IntArray(yCount)
        val yFy = IntArray(yCount)

        for (y in 0 until outH) {
            var u = h1 * y + h2
            var v = h4 * y + h5
            var w = h7 * y + h8
            val rowOff = y * outW
            for (x in 0 until outW) {
                if (abs(w) > 1e-8) {
                    val invW = 1.0 / w
                    val ux = (u * invW).toFloat()
                    val uy = (v * invW).toFloat()
                    if (ux in 0f..dispMaxX && uy in 0f..dispMaxY) {
                        val (rxRaw, ryRaw) = displayToRaw(ux, uy, rawW, rawH, rot)
                        val rx = rxRaw.coerceIn(0f, rawMaxX)
                        val ry = ryRaw.coerceIn(0f, rawMaxY)
                        val ix = min(rawW - 2, rx.toInt())
                        val iy = min(rawH - 2, ry.toInt())
                        val fx = ((rx - ix) * 256f + 0.5f).toInt().coerceIn(0, 256)
                        val fy = ((ry - iy) * 256f + 0.5f).toInt().coerceIn(0, 256)
                        yIdx[rowOff + x] = iy * rawW + ix
                        yFx[rowOff + x] = fx
                        yFy[rowOff + x] = fy
                    }
                }
                u += h0
                v += h3
                w += h6
            }
        }

        val cw = (rawW + 1) / 2
        val ch = (rawH + 1) / 2
        val rawUvMaxX = (cw - 1.001f).coerceAtLeast(0f)
        val rawUvMaxY = (ch - 1.001f).coerceAtLeast(0f)
        val outHalfW = outW / 2
        val outHalfH = outH / 2
        val uvCount = outHalfW * outHalfH
        val uvIdx = IntArray(uvCount) { -1 }
        val uvFx = IntArray(uvCount)
        val uvFy = IntArray(uvCount)

        for (y in 0 until outHalfH) {
            val fullY = y * 2.0 + 0.5
            var u = h0 * 0.5 + h1 * fullY + h2
            var v = h3 * 0.5 + h4 * fullY + h5
            var w = h6 * 0.5 + h7 * fullY + h8
            val rowOff = y * outHalfW
            for (x in 0 until outHalfW) {
                if (abs(w) > 1e-8) {
                    val invW = 1.0 / w
                    val ux = (u * invW).toFloat()
                    val uy = (v * invW).toFloat()
                    if (ux in 0f..dispMaxX && uy in 0f..dispMaxY) {
                        val (rxRaw, ryRaw) = displayToRaw(ux, uy, rawW, rawH, rot)
                        val urx = (rxRaw * 0.5f).coerceIn(0f, rawUvMaxX)
                        val ury = (ryRaw * 0.5f).coerceIn(0f, rawUvMaxY)
                        val ix = min(max(0, cw - 2), urx.toInt())
                        val iy = min(max(0, ch - 2), ury.toInt())
                        val fx = ((urx - ix) * 256f + 0.5f).toInt().coerceIn(0, 256)
                        val fy = ((ury - iy) * 256f + 0.5f).toInt().coerceIn(0, 256)
                        uvIdx[rowOff + x] = iy * cw + ix
                        uvFx[rowOff + x] = fx
                        uvFy[rowOff + x] = fy
                    }
                }
                u += h0 * 2.0
                v += h3 * 2.0
                w += h6 * 2.0
            }
        }

        val built = CachedLut(
            key = key,
            rawW = rawW,
            rawH = rawH,
            outW = outW,
            outH = outH,
            geom = geom,
            yIdx = yIdx,
            yFx = yFx,
            yFy = yFy,
            uvIdx = uvIdx,
            uvFx = uvFx,
            uvFy = uvFy,
        )
        cachedLut = built
        return built
    }

    private fun displayToRaw(ux: Float, uy: Float, rawW: Int, rawH: Int, rot: Int): Pair<Float, Float> =
        when (rot) {
            90 -> Pair(uy, (rawH - 1) - ux)
            180 -> Pair((rawW - 1) - ux, (rawH - 1) - uy)
            270 -> Pair((rawW - 1) - uy, ux)
            else -> Pair(ux, uy)
        }

    private fun normalizeRot(deg: Int): Int {
        val m = ((deg % 360) + 360) % 360
        return when {
            m in 45 until 135 -> 90
            m in 135 until 225 -> 180
            m in 225 until 315 -> 270
            else -> 0
        }
    }
}
