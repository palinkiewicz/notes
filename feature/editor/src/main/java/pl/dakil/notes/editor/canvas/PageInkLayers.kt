package pl.dakil.notes.editor.canvas

import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.unit.IntSize
import pl.dakil.notes.model.BlendId
import pl.dakil.notes.model.Stroke
import pl.dakil.notes.model.isAppendOf
import kotlin.math.ceil
import kotlin.math.floor

internal data class InkWindow(val top: Float, val bottom: Float, val raster: Boolean) {
    companion object {
        fun around(top: Float, bottom: Float, pageHeight: Float, zoom: Float): InkWindow {
            val step = (pageHeight / 8f).coerceAtLeast(1f)
            return InkWindow((floor(top / step) - 1) * step, (ceil(bottom / step) + 1) * step, zoom <= 1f)
        }
    }
}

/** Record immutable runs in paint order. Only the unfinished run changes during handwriting. */
internal class PageInkLayers(private val context: GraphicsContext) {
    private class Run(val layer: GraphicsLayer) {
        var top = 0f
        var left = 0f
        var pixels = 0
        var bottom = 0f
        var recorded = false
        var target = IntSize.Zero
    }

    private class Entry {
        val layers = ArrayList<Run>()
        var strokes: List<Stroke> = emptyList()
        var size = IntSize.Zero
        var ptToPx = Float.NaN
        var pageHeight = Float.NaN
    }

    private val entries = HashMap<Int, Entry>()

    private lateinit var window: InkWindow
    private var remaining = 0

    fun beginFrame(visible: InkWindow, denseLevels: Int) {
        // The budget is in pixels across all dense levels (about 48 MiB of RGBA).
        remaining = 12 * 1024 * 1024 / denseLevels
        window = visible
    }

    fun discard(page: Int) {
        entries.remove(page)?.layers?.forEach { context.releaseGraphicsLayer(it.layer) }
    }

    fun DrawScope.drawPage(
        page: Int,
        strokes: List<Stroke>,
        topPx: Float,
        pageHeightPx: Float,
        size: IntSize,
        ptToPx: Float,
        record: DrawScope.(List<Stroke>) -> Unit,
    ) {
        val entry = entries.getOrPut(page) { Entry() }
        val count = (strokes.size + RUN - 1) / RUN
        while (entry.layers.size > count) context.releaseGraphicsLayer(entry.layers.removeAt(entry.layers.lastIndex).layer)
        val sameScale = entry.size == size && entry.ptToPx == ptToPx && entry.pageHeight == pageHeightPx
        val first = if (sameScale) firstChangedRun(entry.strokes, strokes) else 0
        for (i in first until count) {
            if (i == entry.layers.size) entry.layers.add(Run(context.createGraphicsLayer()))
            val group = strokes.subList(i * RUN, minOf(strokes.size, (i + 1) * RUN))
            val run = entry.layers[i]
            // Bound the render target to this run's ink. Whole-page textures per run would
            // exhaust tablet GPU memory. Multiply needs the actual paper underneath it.
            val left = floor(group.minOf { it.bounds.left } * ptToPx) - 2f
            val top = floor(group.minOf { it.bounds.top } * ptToPx) - 2f
            val width = (ceil(group.maxOf { it.bounds.right } * ptToPx) + 2f - left).toInt()
            val height = (ceil(group.maxOf { it.bounds.bottom } * ptToPx) + 2f - top).toInt()
            val eligible = group.size >= 64 && width in 1..4096 && height in 1..4096 &&
                width * height <= 2 * 1024 * 1024 && group.all { it.blend == BlendId.NORMAL }
            run.pixels = if (eligible) width * height else 0
            run.left = if (eligible) left else 0f
            run.top = if (eligible) top - page * pageHeightPx else 0f
            run.bottom = if (eligible) run.top + height else Float.POSITIVE_INFINITY
            run.target = if (eligible) IntSize(width, height) else size
            run.recorded = false
        }
        entry.strokes = strokes
        entry.size = size
        entry.ptToPx = ptToPx
        entry.pageHeight = pageHeightPx
        for ((i, run) in entry.layers.withIndex()) {
            if (run.pixels > 0 && (topPx + run.bottom < window.top || topPx + run.top > window.bottom)) {
                run.layer.compositingStrategy = CompositingStrategy.Auto
                continue
            }
            if (!run.recorded) {
                val group = strokes.subList(i * RUN, minOf(strokes.size, (i + 1) * RUN))
                run.layer.record(run.target) { translate(-run.left, -run.top) { record(group) } }
                run.recorded = true
            }
            val cache = window.raster && run.pixels in 1..remaining
            if (cache) remaining -= run.pixels
            run.layer.compositingStrategy = if (cache) CompositingStrategy.Offscreen else CompositingStrategy.Auto
            translate(run.left, topPx + run.top) { drawLayer(run.layer) }
        }
    }

    fun retain(keep: IntRange, margin: Int = 2) {
        val iterator = entries.entries.iterator()
        while (iterator.hasNext()) {
            val (page, entry) = iterator.next()
            if (page < keep.first - margin || page > keep.last + margin) {
                entry.layers.forEach { context.releaseGraphicsLayer(it.layer) }
                iterator.remove()
            } else if (page !in keep) {
                for (run in entry.layers) run.layer.compositingStrategy = CompositingStrategy.Auto
            }
        }
    }

    fun releaseAll() {
        for (entry in entries.values) entry.layers.forEach { context.releaseGraphicsLayer(it.layer) }
        entries.clear()
    }
}

private const val RUN = 128

internal fun firstChangedRun(before: List<Stroke>, after: List<Stroke>): Int {
    if (sameStrokes(before, after)) return (after.size + RUN - 1) / RUN
    if (after.isAppendOf(before)) return before.size / RUN
    for (i in 0 until minOf(before.size, after.size)) if (before[i] !== after[i]) return i / RUN
    return minOf(before.size, after.size) / RUN
}

/**
 * Whether two stroke lists hold the same instances in the same order.
 *
 * Identity rather than equality: `Stroke` declares no `equals`, and it does not need one — an edit
 * replaces the strokes it touches with new instances, so an unchanged page is made of the very
 * objects it was recorded from. Order counts because it is paint order.
 */
internal fun sameStrokes(a: List<Stroke>, b: List<Stroke>): Boolean {
    if (a === b) return true
    if (a.size != b.size) return false
    for (i in a.indices) if (a[i] !== b[i]) return false
    return true
}
