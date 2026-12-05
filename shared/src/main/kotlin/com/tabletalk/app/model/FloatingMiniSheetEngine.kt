package com.tabletalk.app.model

import com.tabletalk.app.audio.OboeBackendFormatter
import com.tabletalk.app.audio.TableLayoutClass
import kotlin.math.max
import kotlin.math.min

/**
 * Responsive breakpoint & deterministic Floating Mini-Sheet geometry engine shared across
 * Phone (`390x844`), Alexa Tab 8 (`1340x800`), and Desktop (`1180x760`).
 */
object FloatingMiniSheetEngine {

    private const val MIN_WIDTH_DP = 200f
    private const val MAX_WIDTH_DP = 520f
    private const val MIN_HEIGHT_DP = 170f
    private const val MAX_HEIGHT_DP = 520f

    fun shouldUseSplitView(widthDp: Float, heightDp: Float): Boolean =
        OboeBackendFormatter.classifyTabletLayout(widthDp, heightDp) != TableLayoutClass.COMPACT

    fun captureZoomCrop(
        transform: MapViewportTransform,
        viewportW: Float,
        viewportH: Float,
        pageAspect: Float,
    ): SavedZoomCrop {
        val vw = max(1f, viewportW)
        val vh = max(1f, viewportH)
        val centerNorm = MapGridEngine.screenToBoard(
            sx = vw * 0.5f,
            sy = vh * 0.5f,
            viewportW = vw,
            viewportH = vh,
            boardAspect = pageAspect,
            transform = transform,
        )
        return SavedZoomCrop(
            scale = (if (transform.scale.isFinite()) transform.scale else 1f).coerceIn(1f, 6f),
            focusNormX = (if (centerNorm.x.isFinite()) centerNorm.x else 0.5f).coerceIn(0f, 1f),
            focusNormY = (if (centerNorm.y.isFinite()) centerNorm.y else 0.5f).coerceIn(0f, 1f),
        )
    }

    fun transformForZoomCrop(
        crop: SavedZoomCrop,
        viewportW: Float,
        viewportH: Float,
        pageAspect: Float,
    ): MapViewportTransform {
        val vw = max(1f, viewportW)
        val vh = max(1f, viewportH)
        val scale = (if (crop.scale.isFinite()) crop.scale else 1f).coerceIn(1f, 6f)
        if (scale <= 1.001f) {
            return MapViewportTransform.FIT
        }
        val base = MapGridEngine.computeBaseBoardRect(vw, vh, pageAspect)
        val focusX = (if (crop.focusNormX.isFinite()) crop.focusNormX else 0.5f).coerceIn(0f, 1f)
        val focusY = (if (crop.focusNormY.isFinite()) crop.focusNormY else 0.5f).coerceIn(0f, 1f)
        // At scale = 1, focal point in base coordinates is base.left + focusX * base.width.
        // We want transformedBoardRect left + focusX * (base.width * scale) == vw * 0.5f.
        val cx = vw * 0.5f
        val cy = vh * 0.5f
        val basePtX = base.left + focusX * base.width
        val basePtY = base.top + focusY * base.height
        val panX = -(basePtX - cx) * scale
        val panY = -(basePtY - cy) * scale
        return MapGridEngine.clampTransform(
            transform = MapViewportTransform(scale = scale, panX = panX, panY = panY),
            viewportW = vw,
            viewportH = vh,
            boardAspect = pageAspect,
        )
    }

    fun pinPage(
        existing: FloatingMiniSheetState,
        characterId: String,
        pageId: String,
        pageTitle: String,
        crop: SavedZoomCrop,
    ): FloatingMiniSheetState = existing.copy(
        isPinned = true,
        isCollapsed = false,
        characterId = characterId,
        pageId = pageId,
        pageTitle = pageTitle,
        savedCrop = crop,
    )

    fun setCollapsed(
        state: FloatingMiniSheetState,
        collapsed: Boolean,
    ): FloatingMiniSheetState = state.copy(isCollapsed = collapsed)

    fun cardOffsetPx(
        state: FloatingMiniSheetState,
        containerW: Float,
        containerH: Float,
        cardW: Float,
        cardH: Float,
        margin: Float = 10f,
    ): Pair<Float, Float> {
        val maxX = max(margin, containerW - cardW - margin)
        val maxY = max(margin, containerH - cardH - margin)
        val spanX = max(0f, maxX - margin)
        val spanY = max(0f, maxY - margin)
        val x = (margin + state.posNormX.coerceIn(0f, 1f) * spanX).coerceIn(margin, maxX)
        val y = (margin + state.posNormY.coerceIn(0f, 1f) * spanY).coerceIn(margin, maxY)
        return x to y
    }

    fun dragCard(
        state: FloatingMiniSheetState,
        deltaX: Float,
        deltaY: Float,
        containerW: Float,
        containerH: Float,
        cardW: Float,
        cardH: Float,
        margin: Float = 10f,
    ): FloatingMiniSheetState {
        val (curX, curY) = cardOffsetPx(state, containerW, containerH, cardW, cardH, margin)
        val maxX = max(margin, containerW - cardW - margin)
        val maxY = max(margin, containerH - cardH - margin)
        val spanX = max(1f, maxX - margin)
        val spanY = max(1f, maxY - margin)
        val nextX = (curX + deltaX).coerceIn(margin, maxX)
        val nextY = (curY + deltaY).coerceIn(margin, maxY)
        val normX = ((nextX - margin) / spanX).coerceIn(0f, 1f)
        val normY = ((nextY - margin) / spanY).coerceIn(0f, 1f)
        return state.copy(posNormX = normX, posNormY = normY)
    }

    fun snapToNearestEdge(
        state: FloatingMiniSheetState,
        containerW: Float,
        cardW: Float,
        margin: Float = 10f,
    ): FloatingMiniSheetState {
        val (curX, _) = cardOffsetPx(state, containerW, 1000f, cardW, 100f, margin)
        val cardCenter = curX + cardW * 0.5f
        val snapRight = cardCenter >= containerW * 0.5f
        return state.copy(
            posNormX = if (snapRight) 1f else 0f,
            snappedEdge = if (snapRight) FloatingSnapEdge.RIGHT else FloatingSnapEdge.LEFT,
        )
    }

    fun resizeCard(
        state: FloatingMiniSheetState,
        deltaW: Float,
        deltaH: Float,
        containerW: Float,
        containerH: Float,
    ): FloatingMiniSheetState {
        val maxW = max(MIN_WIDTH_DP, min(MAX_WIDTH_DP, containerW * 0.85f))
        val maxH = max(MIN_HEIGHT_DP, min(MAX_HEIGHT_DP, containerH * 0.78f))
        return state.copy(
            widthDp = (state.widthDp + deltaW).coerceIn(MIN_WIDTH_DP, maxW),
            heightDp = (state.heightDp + deltaH).coerceIn(MIN_HEIGHT_DP, maxH),
        )
    }
}
