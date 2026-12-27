package com.wutinspector.app

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** Bounded, screenshot-only visual measurements; no text or widget recognition. */
object VisualEvidence {
    const val MAX_SIDE = 1024
    const val CHANGE_THRESHOLD = 8

    data class Region(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val empty: Boolean get() = right <= left || bottom <= top
    }

    /** Pixel arrays and mask belong to the caller. Redaction destroys the source pixels. */
    class Frame(val width: Int, val height: Int, val pixels: IntArray) {
        init {
            require(width in 1..MAX_SIDE && height in 1..MAX_SIDE)
            require(pixels.size == width * height)
        }
        internal val hidden = BooleanArray(pixels.size)
        val redactedPixels: Int get() = hidden.count { it }
        fun redact(region: Region): Boolean {
            val left = region.left.coerceIn(0, width)
            val right = region.right.coerceIn(0, width)
            val top = region.top.coerceIn(0, height)
            val bottom = region.bottom.coerceIn(0, height)
            if (left >= right || top >= bottom) return false
            for (y in top until bottom) for (x in left until right) {
                val i = y * width + x
                pixels[i] = 0xff000000.toInt()
                hidden[i] = true
            }
            return true
        }
        fun erase() {
            pixels.fill(0)
            hidden.fill(false)
        }
    }

    /** Convert a user drag in preview coordinates into a clipped pixel region. */
    fun dragRegion(x1: Float, y1: Float, x2: Float, y2: Float,
                   left: Float, top: Float, renderedWidth: Float, renderedHeight: Float,
                   width: Int, height: Int): Region? {
        if (width !in 1..MAX_SIDE || height !in 1..MAX_SIDE ||
            !listOf(x1,y1,x2,y2,left,top,renderedWidth,renderedHeight).all { it.isFinite() } ||
            renderedWidth <= 0f || renderedHeight <= 0f) return null
        val a = (min(x1,x2)-left).coerceIn(0f,renderedWidth) / renderedWidth * width
        val b = (max(x1,x2)-left).coerceIn(0f,renderedWidth) / renderedWidth * width
        val c = (min(y1,y2)-top).coerceIn(0f,renderedHeight) / renderedHeight * height
        val d = (max(y1,y2)-top).coerceIn(0f,renderedHeight) / renderedHeight * height
        if (a >= b || c >= d) return null
        return Region(floor(a).toInt(),floor(c).toInt(),ceil(b).toInt(),ceil(d).toInt())
    }

    enum class Outcome { COMPARED, ASPECT_MISMATCH, NO_COMPARABLE_PIXELS }
    data class Result(
        val outcome: Outcome,
        val gridWidth: Int, val gridHeight: Int,
        val compared: Int, val excluded: Int,
        val exactChanged: Int, val thresholdChanged: Int,
        val resized: Boolean
    ) {
        val exactPercent: Double? get() = if(compared > 0) 100.0 * exactChanged / compared else null
        val thresholdPercent: Double? get() = if(compared > 0) 100.0 * thresholdChanged / compared else null
    }

    /** Compare aligned screenshots, refusing different aspect ratios. Masked pixels never count. */
    fun compare(before: Frame, after: Frame): Result {
        val a = before.width.toDouble()/before.height
        val b = after.width.toDouble()/after.height
        if (abs(a-b)/max(a,b) > 0.01) return Result(
            Outcome.ASPECT_MISMATCH, 0,0,0,0,0,0,false)
        val w = min(before.width,after.width)
        val h = min(before.height,after.height)
        val resized = before.width != after.width || before.height != after.height
        var compared=0; var excluded=0; var exact=0; var threshold=0
        for(y in 0 until h) for(x in 0 until w) {
            // Sample the centre of each normalized grid cell; redaction uses a
            // conservative footprint covering every contributing source pixel.
            if(isHidden(before,x,y,w,h)||isHidden(after,x,y,w,h)) {excluded++;continue}
            val ai=((2L*y+1)*before.height/(2L*h)).toInt()*before.width+
                ((2L*x+1)*before.width/(2L*w)).toInt()
            val bi=((2L*y+1)*after.height/(2L*h)).toInt()*after.width+
                ((2L*x+1)*after.width/(2L*w)).toInt()
            val ap=opaque(before.pixels[ai]); val bp=opaque(after.pixels[bi])
            compared++
            if(ap!=bp)exact++
            if (max(abs((ap shr 16 and 255)-(bp shr 16 and 255)),
                    max(abs((ap shr 8 and 255)-(bp shr 8 and 255)),abs((ap and 255)-(bp and 255))))
                > CHANGE_THRESHOLD) threshold++
        }
        return Result(if(compared==0) Outcome.NO_COMPARABLE_PIXELS else Outcome.COMPARED,
            w,h,compared,excluded,exact,threshold,resized)
    }

    private fun isHidden(frame: Frame, x: Int, y: Int, w: Int, h: Int): Boolean {
        val xl=(x.toLong()*frame.width/w).toInt()
        val xr=(((x+1L)*frame.width+w-1)/w).toInt().coerceAtMost(frame.width)
        val yt=(y.toLong()*frame.height/h).toInt()
        val yb=(((y+1L)*frame.height+h-1)/h).toInt().coerceAtMost(frame.height)
        for(sy in yt until yb)for(sx in xl until xr)if(frame.hidden[sy*frame.width+sx])return true
        return false
    }

    /** White-backed RGB avoids interpreting invisible colour channels of transparent pixels. */
    fun opaque(pixel: Int): Int {
        val alpha=pixel ushr 24
        if(alpha==255)return pixel
        fun mix(c:Int)=(c*alpha+255*(255-alpha)+127)/255
        return 0xff000000.toInt() or (mix(pixel shr 16 and 255) shl 16) or
            (mix(pixel shr 8 and 255) shl 8) or mix(pixel and 255)
    }
}
