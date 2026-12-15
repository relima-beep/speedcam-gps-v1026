package com.speedcam.gps

import android.app.Activity
import android.content.Context
import android.app.AlertDialog
import android.graphics.Bitmap
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.MatrixTransformation
import kotlin.math.*

/** Offline translation-only motion estimation. Apply to raw video BEFORE adding overlays. */
@UnstableApi
object RecordingStabilizer {
    enum class Strength(val window: Int, val zoom: Float) {
        OFF(0, 1f), LOW(8, 1.06f), MEDIUM(16, 1.12f), HIGH(26, 1.22f)
    }
    fun get(activity: Activity): Strength = Strength.entries.getOrElse(
        activity.getSharedPreferences("recording_stabilizer", 0).getInt("strength", 0)) { Strength.OFF }
    fun showSettings(activity: Activity) {
        AlertDialog.Builder(activity).setTitle("Digital stabilisering – endast sparad video")
            .setSingleChoiceItems(arrayOf("Av", "Låg", "Medel", "Hög"), get(activity).ordinal) { dialog, index ->
                activity.getSharedPreferences("recording_stabilizer", 0).edit().putInt("strength", index).apply()
                dialog.dismiss()
            }.setNegativeButton("Stäng", null).show()
    }
    private const val W = 96
    private const val H = 64
    private const val STEP = 33_333L
    private data class Point(val x: Float, val y: Float)
    private fun gray(bitmap: Bitmap): IntArray {
        val scaled = Bitmap.createScaledBitmap(bitmap, W, H, true)
        val pixels = IntArray(W * H)
        scaled.getPixels(pixels, 0, W, 0, 0, W, H)
        if (scaled !== bitmap) scaled.recycle()
        bitmap.recycle()
        return IntArray(pixels.size) { i ->
            val p = pixels[i]; (77 * ((p shr 16) and 255) + 150 * ((p shr 8) and 255) + 29 * (p and 255)) shr 8
        }
    }
    private fun motion(a: IntArray, b: IntArray): Point {
        var best = Double.POSITIVE_INFINITY
        var bx = 0; var by = 0
        for (dy in -6..6) for (dx in -6..6) {
            var sum = 0; var count = 0
            for (y in 12 until H-12 step 3) for (x in 12 until W-12 step 3) {
                sum += abs(a[y*W+x] - b[(y+dy)*W+x+dx]); count++
            }
            val score = sum.toDouble()/count + 0.08*(abs(dx)+abs(dy))
            if (score < best) { best = score; bx = dx; by = dy }
        }
        // Ignore abrupt scene changes and ambiguous flat frames.
        if (best > 40 || a.maxOrNull()!! - a.minOrNull()!! < 20) return Point(0f,0f)
        return Point(bx.toFloat(),by.toFloat())
    }
    /** Blocking analysis: call on a worker thread. Null means use the original export. */
    fun analyze(activity: Context, uri: Uri, strength: Strength): MatrixTransformation? {
        if (strength == Strength.OFF) return null
        val r = MediaMetadataRetriever()
        val path = mutableListOf<Point>()
        var stepUs = STEP
        try {
            r.setDataSource(activity, uri)
            val duration = (r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: return null)*1000
            if (duration < STEP) return null
            // Högst ~450 bildrutor oavsett längd (v10.34): analysen får
            // inte blockera HUD-exportkön i minuter per lins/segment.
            stepUs = HudExportLogic.analysisStepUs(duration)
            var prev: IntArray? = null
            var current = Point(0f,0f)
            var t = 0L
            while(t < duration) {
                val bitmap = r.getScaledFrameAtTime(t, MediaMetadataRetriever.OPTION_CLOSEST, W,H)
                if (bitmap == null) return null
                val next = gray(bitmap)
                prev?.let { val d = motion(it,next); current = Point(current.x+d.x,current.y+d.y) }
                path.add(current); prev = next; t += stepUs
            }
        } finally { r.release() }
        if (path.size < 2) return null
        val z = strength.zoom
        val limit = z-1f
        val corrections = path.mapIndexed { i,p ->
            val lo = max(0,i-strength.window); val hi = min(path.lastIndex,i+strength.window)
            var x=0f; var y=0f; var n=0f
            for (j in lo..hi) {
                val weight = (strength.window + 1 - abs(i-j)).toFloat()
                x += path[j].x * weight; y += path[j].y * weight; n += weight
            }
            Point((2*z*(x/n-p.x)/W).coerceIn(-limit,limit), (-2*z*(y/n-p.y)/H).coerceIn(-limit,limit))
        }
        // Extra mjukning (3-tap) så korrigeringen inte rycker mellan bildrutor.
        val smoothed = corrections.mapIndexed { i, c ->
            val prev = corrections[max(0, i - 1)]
            val next = corrections[min(corrections.lastIndex, i + 1)]
            Point((prev.x + 2f * c.x + next.x) / 4f, (prev.y + 2f * c.y + next.y) / 4f)
        }
        return MatrixTransformation { us ->
            val pos = (us.toDouble()/stepUs).coerceIn(0.0,smoothed.lastIndex.toDouble())
            val i = pos.toInt(); val j = min(i+1,smoothed.lastIndex); val f=(pos-i).toFloat()
            val a=smoothed[i]; val b=smoothed[j]
            Matrix().apply { setScale(z,z); postTranslate(a.x+(b.x-a.x)*f,a.y+(b.y-a.y)*f) }
        }
    }
}
