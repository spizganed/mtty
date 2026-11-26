package com.spizganed.mtty

import org.junit.Assert.assertEquals
import org.junit.Test

class AttachImageTest {
    @Test fun aBigPictureFitsTheLongEdge() {
        assertEquals(706 to 1568, fitInside(1080, 2400))
        assertEquals(1568 to 868, fitInside(2160, 1196))
    }

    @Test fun aSmallPictureKeepsItsSize() {
        assertEquals(800 to 600, fitInside(800, 600))
        assertEquals(1568 to 1568, fitInside(1568, 1568))
    }
}
