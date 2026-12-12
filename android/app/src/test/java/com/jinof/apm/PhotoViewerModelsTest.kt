package com.jinof.apm

import org.junit.Assert.assertEquals
import org.junit.Test

class PhotoViewerModelsTest {
    @Test
    fun viewerSelectsExactTappedPhotoBeforeUriFallback() {
        val items = listOf("new", "middle", "old").map { PhotoViewerItem(it, "content://apm.test/$it", "$it.jpg", null) }
        assertEquals(1, PhotoViewerNavigator.selectedIndex(items, "middle", items.last().uri))
        assertEquals(1, PhotoViewerNavigator.selectedIndex(items, "middle", ""))
        assertEquals(2, PhotoViewerNavigator.selectedIndex(items, "", "content://apm.test/old"))
        assertEquals(-1, PhotoViewerNavigator.selectedIndex(items, "missing", "content://missing"))
    }

    @Test
    fun adjacentNavigationStopsAtSequenceBoundaries() {
        assertEquals(0, PhotoViewerNavigator.previous(0, 3))
        assertEquals(0, PhotoViewerNavigator.previous(1, 3))
        assertEquals(1, PhotoViewerNavigator.next(0, 3))
        assertEquals(2, PhotoViewerNavigator.next(2, 3))
        assertEquals(-1, PhotoViewerNavigator.previous(0, 0))
        assertEquals(-1, PhotoViewerNavigator.next(0, 0))
    }

    private fun transform(
        zoom: Float,
        panX: Float = 0f,
        panY: Float = 0f,
        current: PhotoViewerTransform = PhotoViewerTransform(),
        viewport: Float = 1_000f,
        width: Float = 1_000f,
        height: Float = 2_000f,
    ) = PhotoViewerTransformPolicy.update(current, zoom, panX, panY, viewport, viewport, width, height)

    @Test
    fun zoomAndPanClampToFitImageAndViewportBounds() {
        val zoomed = transform(10f, 10_000f, -10_000f)
        assertEquals(PhotoViewerTransform(PhotoViewerTransformPolicy.MIN_MAX_SCALE, 750f, -2_000f), zoomed)
        assertEquals(PhotoViewerTransform(), transform(0.01f, 100f, 100f, zoomed))
    }

    @Test
    fun missingViewportCannotCreateUnboundedPan() {
        val current = PhotoViewerTransform(offsetX = 50f, offsetY = 50f)
        assertEquals(PhotoViewerTransform(2f), transform(2f, 500f, 500f, current, viewport = 0f, height = 500f))
    }

    @Test
    fun largeOriginalCanZoomToOneSourcePixelPerDisplayPixel() {
        assertEquals(12f, PhotoViewerTransformPolicy.maximumScale(1_000f, 1_000f, 12_000f, 3_000f), 0f)
        assertEquals(12f, transform(100f, width = 12_000f, height = 3_000f).scale, 0f)
    }
}
