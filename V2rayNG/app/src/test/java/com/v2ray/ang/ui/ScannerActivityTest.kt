package com.v2ray.ang.ui

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ScannerActivityTest {

    @Test
    fun qrImageSampleSize_keepsNormalPhotosAndScreenshotsAtFullSize() {
        assertEquals(1, qrImageSampleSize(1080, 2400))
        assertEquals(1, qrImageSampleSize(4096, 3072))
    }

    @Test
    fun qrImageSampleSize_shrinksVeryLargePhotosOnEitherAxis() {
        assertEquals(2, qrImageSampleSize(8160, 6120))
        assertEquals(4, qrImageSampleSize(9000, 12240))
    }

    @Test
    fun qrImageSampleSize_acceptsUnreadableBounds() {
        assertEquals(1, qrImageSampleSize(-1, -1))
    }
}
