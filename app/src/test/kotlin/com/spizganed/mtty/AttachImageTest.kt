package com.spizganed.mtty
import com.spizganed.mtty.ui.glass.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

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

class ExifTurnTest {
    @org.junit.Test fun mapsOrientations() {
        org.junit.Assert.assertEquals(ExifTurn(90, false), exifTurn(6))
        org.junit.Assert.assertEquals(ExifTurn(270, false), exifTurn(8))
        org.junit.Assert.assertEquals(ExifTurn(180, false), exifTurn(3))
        org.junit.Assert.assertEquals(ExifTurn(0, true), exifTurn(2))
        org.junit.Assert.assertEquals(ExifTurn(270, true), exifTurn(5))
        org.junit.Assert.assertEquals(ExifTurn(90, true), exifTurn(7))
        org.junit.Assert.assertTrue(exifTurn(1).upright)
        org.junit.Assert.assertTrue(exifTurn(0).upright)
    }
}
