package com.speedcam.gps

import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Appens inbyggda filmvisning (v10.49): filmen ska visas centrerad
 * i rätt aspektförhållande inom visningsytan – aldrig vänsterställd
 * med grå yta bredvid (Olegs v10.48-skärmbild: stående film i
 * vänstra halvan). Ren logik, testbar utan Android.
 */
object VideoDisplayLogic {

    /** Visningsmått efter rotationsmetadata (90/270 byter bredd/höjd). */
    fun displaySize(width: Int, height: Int, rotationDeg: Int): Pair<Int, Int> =
        PipLogic.displaySize(width, height, rotationDeg)

    /**
     * Största storlek med filmens aspekt som får plats i
     * [maxWidth]×[maxHeight]. Ogiltiga mått ger hela ytan.
     */
    fun fitSize(
        videoWidth: Int, videoHeight: Int, rotationDeg: Int,
        maxWidth: Int, maxHeight: Int,
    ): Pair<Int, Int> {
        if (maxWidth <= 0 || maxHeight <= 0) return 0 to 0
        val (vw, vh) = displaySize(videoWidth, videoHeight, rotationDeg)
        if (vw <= 0 || vh <= 0) return maxWidth to maxHeight
        val scale = min(maxWidth.toFloat() / vw, maxHeight.toFloat() / vh)
        return maxOf(1, (vw * scale).roundToInt()) to
            maxOf(1, (vh * scale).roundToInt())
    }
}
