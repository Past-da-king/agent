package com.past9.phoneaos.assist

import android.graphics.Bitmap

/**
 * A 16x16 brightness grid off a frame, so the governor can tell a still screen from a moving one for the price of one
 * tiny downscale. Same scale and threshold as the assistant's own frame check ([FrameDiff]), so "changed" means the same
 * thing in both places.
 */
object SeeGrid {
    fun of(bmp: Bitmap): IntArray {
        val side = FrameDiff.SIDE
        val tiny = Bitmap.createScaledBitmap(bmp, side, side, true)
        val px = IntArray(side * side)
        tiny.getPixels(px, 0, side, 0, 0, side, side)
        if (tiny !== bmp) tiny.recycle()
        return IntArray(px.size) { FrameDiff.luma(px[it]) }
    }
}
