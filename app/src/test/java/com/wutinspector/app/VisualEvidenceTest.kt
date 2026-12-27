package com.wutinspector.app

import org.junit.Assert.*
import org.junit.Test

class VisualEvidenceTest {
    private fun frame(w:Int,h:Int,c:Int=0xff112233.toInt())=
        VisualEvidence.Frame(w,h,IntArray(w*h){c})

    @Test fun exactAndThresholdPercent() {
        val a=frame(2,2)
        val b=frame(2,2)
        b.pixels[0]=0xff122233.toInt() // exact difference but below threshold
        b.pixels[1]=0xffaa2233.toInt()
        val r=VisualEvidence.compare(a,b)
        assertEquals(VisualEvidence.Outcome.COMPARED,r.outcome)
        assertEquals(50.0,r.exactPercent!!,0.001)
        assertEquals(25.0,r.thresholdPercent!!,0.001)
    }
    @Test fun dragClipsLetterboxAndRedactionDestroysPixels() {
        val r=VisualEvidence.dragRegion(-100f,20f,70f,80f,20f,20f,100f,100f,10,10)!!
        assertEquals(VisualEvidence.Region(0,0,5,6),r)
        val f=frame(10,10)
        assertTrue(f.redact(r))
        assertEquals(30,f.redactedPixels)
        assertEquals(0xff000000.toInt(),f.pixels[0])
        assertEquals(0xff112233.toInt(),f.pixels[9])
        assertNull(VisualEvidence.dragRegion(-50f,0f,-10f,100f,20f,20f,100f,100f,10,10))
        assertFalse(f.redact(VisualEvidence.Region(-20,-20,-5,-5)))
    }
    @Test fun maskedFootprintNeverCompared() {
        val a=frame(4,4)
        val b=frame(2,2)
        a.redact(VisualEvidence.Region(0,0,1,1))
        b.pixels[0]=0xffffffff.toInt()
        val r=VisualEvidence.compare(a,b)
        assertTrue(r.resized)
        assertEquals(3,r.compared)
        assertEquals(1,r.excluded)
        assertEquals(0,r.exactChanged)
    }
    @Test fun fullMaskAndMismatchedAspectAreUnavailableNotZeroPercent() {
        val a=frame(2,2)
        a.redact(VisualEvidence.Region(0,0,2,2))
        assertEquals(VisualEvidence.Outcome.NO_COMPARABLE_PIXELS,VisualEvidence.compare(a,frame(2,2)).outcome)
        assertNull(VisualEvidence.compare(a,frame(2,2)).thresholdPercent)
        assertEquals(VisualEvidence.Outcome.ASPECT_MISMATCH,VisualEvidence.compare(a,frame(2,3)).outcome)
    }
    @Test fun transparentPixelsDoNotExposeHiddenColourChannels() {
        val a=frame(1,1,0x00112233)
        val b=frame(1,1,0x00aabbcc)
        assertEquals(0,VisualEvidence.compare(a,b).exactChanged)
    }
    @Test fun dimensionsAndInvalidCoordinatesBounded() {
        assertThrows(IllegalArgumentException::class.java){frame(1025,1)}
        assertNull(VisualEvidence.dragRegion(Float.NaN,0f,10f,10f,0f,0f,10f,10f,5,5))
    }
}
