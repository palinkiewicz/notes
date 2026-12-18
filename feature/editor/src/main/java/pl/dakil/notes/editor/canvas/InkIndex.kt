package pl.dakil.notes.editor.canvas

import pl.dakil.notes.model.Block
import pl.dakil.notes.model.InkBlock
import pl.dakil.notes.model.RenderOrder
import pl.dakil.notes.model.Stroke
import pl.dakil.notes.model.appending
import pl.dakil.notes.model.isAppendOf
import kotlin.math.ceil
import kotlin.math.floor

/** A change outside the last visible layer can change paint order, so rebuild in that case. */
internal class InkIndex(
    private val order: RenderOrder,
    private val pageCount: Int,
    private val height: Float,
    private val paged: Boolean,
) {
    private var previous: List<Block>? = null
    private var levels = emptyMap<Int, InkLevel>()

    fun update(blocks: List<Block>, selected: Set<Stroke>): Map<Int, InkLevel> {
        val before = previous
        previous = if (selected.isEmpty()) blocks else null
        val added = if (before != null && previous != null) singleAppend(before, blocks) else null
        levels = if (added == null || pageCount <= 0 || height <= 0f) {
            inkLevels(blocks, order, pageCount, height, paged, selected)
        } else {
            val level = order.levelOf(added.tool)
            val old = levels.getValue(level).buckets
            val pages = old.pages.toMutableList()
            val reach = old.lastPage.copyOf()
            val bounds = added.coreBounds
            var page = floor(bounds.top / height).toInt().coerceAtLeast(0)
            if (paged) {
                while (page < pageCount && page * height < bounds.bottom) {
                    pages[page] = pages[page].appending(added)
                    page++
                }
            } else {
                page = page.coerceAtMost(pageCount - 1)
                pages[page] = pages[page].appending(added)
                val end = (ceil(bounds.bottom / height).toInt() - 1).coerceIn(page, pageCount - 1)
                reach[page] = maxOf(reach[page], end)
            }
            levels + (level to InkLevel(PageBuckets(pages, reach), emptyList()))
        }
        return levels
    }

    private fun singleAppend(before: List<Block>, after: List<Block>): Stroke? {
        if (before.size != after.size) return null
        var added: Stroke? = null
        for (i in after.indices) {
            val a = before[i]
            val b = after[i]
            if (added != null && b is InkBlock && b.visible) return null
            if (a === b) continue
            if (a !is InkBlock || b !is InkBlock || !b.visible ||
                !b.strokes.isAppendOf(a.strokes) || b.copy(strokes = a.strokes) != a
            ) return null
            added = b.strokes.last()
        }
        return added
    }
}
