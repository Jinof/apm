package com.jinof.apm

import kotlin.math.max
import kotlin.math.min

data class PhotoViewerItem(
    val photoId: String,
    val uri: String,
    val displayName: String,
    val dateTakenMillis: Long?,
)

data class PhotoViewerTransform(
    val scale: Float = PhotoViewerTransformPolicy.MIN_SCALE,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
)

object PhotoViewerNavigator {
    fun selectedIndex(photos: List<PhotoViewerItem>, requestedPhotoId: String, requestedUri: String): Int {
        if (requestedPhotoId.isNotBlank()) {
            val byId = photos.indexOfFirst { it.photoId == requestedPhotoId }
            if (byId >= 0) return byId
        }
        return if (requestedUri.isBlank()) -1 else photos.indexOfFirst { it.uri == requestedUri }
    }

    fun previous(index: Int, size: Int): Int = (index - 1).coerceInValidRange(size)

    fun next(index: Int, size: Int): Int = (index + 1).coerceInValidRange(size)

    private fun Int.coerceInValidRange(size: Int): Int = when {
        size <= 0 -> -1
        else -> coerceIn(0, size - 1)
    }
}

object PhotoViewerTransformPolicy {
    const val MIN_SCALE = 1f
    const val MIN_MAX_SCALE = 5f

    private fun fit(width: Float, height: Float, imageWidth: Float, imageHeight: Float) =
        if (width <= 0f || height <= 0f || imageWidth <= 0f || imageHeight <= 0f) 0f
        else min(width / imageWidth, height / imageHeight)

    private fun maximumScale(fit: Float) = if (fit > 0f) max(MIN_MAX_SCALE, 1f / fit) else MIN_MAX_SCALE

    fun maximumScale(viewportWidth: Float, viewportHeight: Float, imageWidth: Float, imageHeight: Float) =
        maximumScale(fit(viewportWidth, viewportHeight, imageWidth, imageHeight))

    fun update(
        current: PhotoViewerTransform,
        zoomChange: Float,
        panX: Float,
        panY: Float,
        viewportWidth: Float,
        viewportHeight: Float,
        imageWidth: Float,
        imageHeight: Float,
    ): PhotoViewerTransform {
        val fit = fit(viewportWidth, viewportHeight, imageWidth, imageHeight)
        val scale = (current.scale * zoomChange).coerceIn(MIN_SCALE, maximumScale(fit))
        if (fit == 0f) return PhotoViewerTransform(scale)
        fun pan(offset: Float, image: Float, viewport: Float): Float {
            val limit = (image * fit * scale - viewport) / 2f
            return if (limit <= 0f) 0f else offset.coerceIn(-limit, limit)
        }
        return PhotoViewerTransform(
            scale,
            pan(current.offsetX + panX, imageWidth, viewportWidth),
            pan(current.offsetY + panY, imageHeight, viewportHeight),
        )
    }
}
