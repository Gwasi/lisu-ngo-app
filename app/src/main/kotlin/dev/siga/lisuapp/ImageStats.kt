package dev.siga.lisuapp

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.max

/**
 * A measurement you can take from a photograph without knowing what is in it.
 *
 * iOS had exactly one of these (`ImageStats.neighbourDifference` in `ScanView.swift`) and it is
 * used for one thing: telling whether a zoomed camera frame actually came back finer than the
 * uncropped one. A zoom that only upscales the same pixels is a lie the camera tells you, and the
 * only way to notice is to measure the returned frames instead of the request. It is also the
 * weakest possible instrument -- see the note about a blank sky below -- and is deliberately not
 * used to decide anything about a page of text.
 *
 * The number is the mean absolute difference between horizontally adjacent pixels, sampled on a
 * coarse grid, over as many channels as the image actually carries. Flat areas cancel out; text
 * and edges raise it. So a larger number means a coarser picture, and two identical numbers mean
 * the picture did not change.
 *
 * Ported faithfully from the Swift. What is identical, and what is not:
 *
 *  - Same grid: `stepX = max(1, width / 160)`, `stepY = max(1, height / 120)`, and the same
 *    `x < width - 2`, `y < height - 2` bounds, so the same pixels are visited.
 *  - Same guard: below 9x9 nothing is sampled, and fewer than 100 samples returns null rather
 *    than a number that looks like a measurement.
 *  - Same channels: iOS read the raw `CGImage` bytes and compared `min(components, 3)` of each
 *    adjacent pair, which for an RGBA or RGB buffer is R, G and B. `Bitmap.getPixels` hands back
 *    packed ARGB, so the same three channels are read out of the int. An RGB_565 bitmap arrives
 *    as ARGB too, which makes this measure *more* faithful to iOS here, not less: iOS skipped the
 *    padding byte of a padded row, and this never has one.
 *
 * What iOS could do that this cannot, stated rather than faked:
 *
 *  - iOS took a `CIImage`, so it could measure any image source. This takes a `Bitmap`. A
 *    CameraX analysis frame is YUV (usually NV21), where the chroma planes are subsampled, so a
 *    number taken from it would not be the same measure and is deliberately not offered.
 *  - iOS's raw byte pointer covered the whole image; `getPixels` is called one row at a time to
 *    keep the buffer at one row instead of a whole frame. The sampled values are the same.
 *
 * There is no exposure number to port: the iOS file never measured exposure, brightness or a
 * focus metric, and this file does not invent one.
 */
object ImageStats {

    /**
     * Mean absolute difference between horizontally adjacent pixels, or null when the image is
     * too small to sample. Larger means coarser. See the header for what this can and cannot
     * tell you.
     */
    fun neighbourDifference(image: Bitmap): Double? {
        val width = image.width
        val height = image.height
        if (width <= 8 || height <= 8) return null

        var total = 0.0
        var samples = 0
        val stepX = max(1, width / 160)
        val stepY = max(1, height / 120)
        val row = IntArray(width)

        var y = 0
        while (y < height - 2) {
            // One row at a time. `x + 1` is always inside the row because the loop stops at
            // width - 2, which is the same bounds check iOS made against the byte count.
            image.getPixels(row, 0, width, 0, y, width, 1)
            var x = 0
            while (x < width - 2) {
                val here = row[x]
                val next = row[x + 1]
                // R, G, B -- the three channels iOS compared.
                val hereR = (here shr 16) and 0xFF
                val hereG = (here shr 8) and 0xFF
                val hereB = here and 0xFF
                val nextR = (next shr 16) and 0xFF
                val nextG = (next shr 8) and 0xFF
                val nextB = next and 0xFF
                total += abs((hereR - nextR).toDouble())
                total += abs((hereG - nextG).toDouble())
                total += abs((hereB - nextB).toDouble())
                samples += 3
                x += stepX
            }
            y += stepY
        }
        if (samples <= 100) return null
        return total / samples.toDouble()
    }
}
