package pl.dakil.notes.editor

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.dakil.notes.editor.canvas.InkIndex
import pl.dakil.notes.editor.canvas.InkWindow
import pl.dakil.notes.editor.canvas.firstChangedRun
import pl.dakil.notes.model.appending
import pl.dakil.notes.editor.canvas.inkLevels
import pl.dakil.notes.editor.canvas.sameStrokes
import pl.dakil.notes.editor.canvas.strokesByPage
import pl.dakil.notes.editor.canvas.strokesByTopPage
import pl.dakil.notes.model.BlendId
import pl.dakil.notes.model.BlockId
import pl.dakil.notes.model.InkBlock
import pl.dakil.notes.model.Rect
import pl.dakil.notes.model.RenderLayer
import pl.dakil.notes.model.RenderOrder
import pl.dakil.notes.model.Stroke
import pl.dakil.notes.model.ToolId

/**
 * Which page a committed stroke is painted on.
 *
 * The paged view draws one clipped pass per page, and this grouping is what it draws from. Getting
 * it wrong is the sort of thing that only shows up as ink missing from the bottom of a page, or a
 * stray dot at the top of the next one, so the boundary cases are pinned down here rather than by
 * scrolling around on a device.
 */
class StrokesByPageTest {

    private val pageHeight = 100f

    private fun stroke(top: Float, bottom: Float, tool: ToolId = ToolId.PEN) = Stroke(
        tool, -1, 2f, BlendId.NORMAL,
        xs = floatArrayOf(0f, 10f),
        ys = floatArrayOf(top, bottom),
    )

    private fun layer(vararg strokes: Stroke, visible: Boolean = true) = InkBlock(
        id = BlockId("ink"),
        z = 0,
        rect = Rect(0f, 0f, 100f, 1000f),
        strokes = strokes.toList(),
        visible = visible,
    )

    @Test
    fun `a stroke well inside one page lands on that page alone`() {
        val s = stroke(120f, 180f)
        val pages = strokesByPage(listOf(layer(s)), pageCount = 3, pageHeight = pageHeight)

        assertEquals(emptyList<Stroke>(), pages[0])
        assertEquals(listOf(s), pages[1])
        assertEquals(emptyList<Stroke>(), pages[2])
    }

    @Test
    fun `a stroke drawn across a page break is painted on both sides of the join`() {
        // It is one continuous stroke in the document — the break is presentation — so each page's
        // clipped pass has to be given it in order to paint its own half.
        val s = stroke(80f, 130f)
        val pages = strokesByPage(listOf(layer(s)), pageCount = 3, pageHeight = pageHeight)

        assertEquals(listOf(s), pages[0])
        assertEquals(listOf(s), pages[1])
        assertEquals(emptyList<Stroke>(), pages[2])
    }

    @Test
    fun `a stroke ending exactly on a boundary stays off the page below`() {
        // This is the case the centreline rule exists for. Judged by the inflated bounds instead,
        // half of the stroke's round end cap would be painted at the very top of the next page as
        // a dot that belongs to nothing.
        val s = stroke(50f, 100f)
        val pages = strokesByPage(listOf(layer(s)), pageCount = 3, pageHeight = pageHeight)

        assertEquals(listOf(s), pages[0])
        assertEquals(emptyList<Stroke>(), pages[1])
    }

    @Test
    fun `a stroke starting exactly on a boundary belongs to the page it opens`() {
        val s = stroke(100f, 150f)
        val pages = strokesByPage(listOf(layer(s)), pageCount = 3, pageHeight = pageHeight)

        assertEquals(emptyList<Stroke>(), pages[0])
        assertEquals(listOf(s), pages[1])
    }

    @Test
    fun `a hidden layer contributes nothing`() {
        val s = stroke(10f, 20f)
        val pages = strokesByPage(
            listOf(layer(s, visible = false)), pageCount = 2, pageHeight = pageHeight,
        )
        assertTrue(pages.all { it.isEmpty() })
    }

    @Test
    fun `layers keep their paint order within a page`() {
        // Two layers' strokes are concatenated per page, and the lower layer has to stay underneath
        // the one above it — the grouping must not become a way to reorder the document.
        val under = stroke(10f, 20f)
        val over = stroke(30f, 40f)
        val lower = InkBlock(BlockId("a"), z = 0, rect = Rect.ZERO, strokes = listOf(under))
        val upper = InkBlock(BlockId("b"), z = 1, rect = Rect.ZERO, strokes = listOf(over))

        val pages = strokesByPage(listOf(lower, upper), pageCount = 1, pageHeight = pageHeight)

        assertEquals(2, pages[0].size)
        assertSame(under, pages[0][0])
        assertSame(over, pages[0][1])
    }

    @Test
    fun `a stroke hanging past the last page is not lost off the end of the buckets`() {
        // Pages can be removed while ink remains below them; walking off the end of the list would
        // be an index crash rather than a missing stroke.
        val s = stroke(180f, 260f)
        val pages = strokesByPage(listOf(layer(s)), pageCount = 2, pageHeight = pageHeight)

        assertEquals(listOf(s), pages[1])
        assertEquals(2, pages.size)
    }

    @Test
    fun `an excluded stroke is left out of every page it would have been on`() {
        // The current selection is kept out of these buckets because the overlay redraws it itself
        // under the live transform. Missing it from one bucket would paint a stroke being dragged
        // twice: once following the finger and once still lying where it started.
        val selected = stroke(80f, 120f)
        val other = stroke(10f, 20f)
        val pages = strokesByPage(
            listOf(layer(selected, other)),
            pageCount = 2,
            pageHeight = pageHeight,
            exclude = setOf(selected),
        )

        assertEquals(listOf(other), pages[0])
        assertTrue(pages[1].isEmpty())
    }

    @Test
    fun `a stroke above the first page is clamped onto it rather than dropped`() {
        // Negative document y is reachable by dragging a selection upwards; it must not index a
        // bucket that does not exist.
        val s = stroke(-40f, 20f)
        val pages = strokesByPage(listOf(layer(s)), pageCount = 2, pageHeight = pageHeight)

        assertEquals(listOf(s), pages[0])
    }

    // ---- Continuous view: one page per stroke ---------------------------------------------------

    @Test
    fun `in continuous view a stroke across a page break is recorded on the page it starts on only`() {
        // The two pages meet with no gap, so clipping a stroke at the join from both sides would
        // leave the anti-aliased edges of two clips along one line: a hairline seam through it.
        val s = stroke(80f, 130f)
        val buckets = strokesByTopPage(listOf(layer(s)), pageCount = 3, pageHeight = pageHeight)

        assertEquals(listOf(s), buckets.pages[0])
        assertTrue(buckets.pages[1].isEmpty())
    }

    @Test
    fun `a page whose ink runs down onto the next is drawn for as long as that next page is`() {
        // Otherwise scrolling the top page out of the window would take the tail of the stroke,
        // still on screen on the page below, away with it.
        val s = stroke(80f, 230f)
        val buckets = strokesByTopPage(listOf(layer(s)), pageCount = 3, pageHeight = pageHeight)

        assertArrayEquals(intArrayOf(2, 1, 2), buckets.lastPage)
    }

    @Test
    fun `a stroke that stops exactly on a page edge does not reach the page below`() {
        // The same centreline rule the clipped buckets follow: reaching a page by its very edge is
        // not being on it, and holding it open would draw a page for nothing.
        val s = stroke(50f, 100f)
        val buckets = strokesByTopPage(listOf(layer(s)), pageCount = 2, pageHeight = pageHeight)

        assertArrayEquals(intArrayOf(0, 1), buckets.lastPage)
    }

    @Test
    fun `in continuous view a stroke off either end of the document is kept on the nearest page`() {
        // Dragging a selection above the first page or below the last is possible, and the ink
        // must still be drawn rather than indexing a bucket that does not exist.
        val above = stroke(-40f, -10f)
        val below = stroke(250f, 280f)
        val buckets = strokesByTopPage(listOf(layer(above, below)), pageCount = 2, pageHeight = pageHeight)

        assertEquals(listOf(above), buckets.pages[0])
        assertEquals(listOf(below), buckets.pages[1])
    }

    @Test
    fun `in continuous view the selection is left out too, and paint order is kept`() {
        val first = stroke(10f, 20f)
        val selected = stroke(30f, 40f)
        val last = stroke(50f, 60f)
        val buckets = strokesByTopPage(
            listOf(layer(first, selected, last)),
            pageCount = 1,
            pageHeight = pageHeight,
            exclude = setOf(selected),
        )

        assertEquals(2, buckets.pages[0].size)
        assertSame(first, buckets.pages[0][0])
        assertSame(last, buckets.pages[0][1])
    }

    // ---- When a page's recording is stale --------------------------------------------------------

    @Test
    fun `a page made of the same stroke instances is not recorded again`() {
        // Every edit rebuilds the bucket lists, so the lists themselves are always new; a page whose
        // ink nobody touched has to be recognised by what is in them, or one stroke written on page
        // one would re-record all the others.
        val a = stroke(10f, 20f)
        val b = stroke(30f, 40f)
        assertTrue(sameStrokes(listOf(a, b), listOf(a, b)))
    }

    @Test
    fun `a stroke replaced by an identical-looking one makes the page stale`() {
        // Moving a page or a selection replaces its strokes with new instances at new places; the
        // geometry is what changed, so identity is the only thing it is safe to compare.
        val a = stroke(10f, 20f)
        assertFalse(sameStrokes(listOf(a), listOf(stroke(10f, 20f))))
    }

    @Test
    fun `reordering the strokes on a page makes it stale, because order is paint order`() {
        val a = stroke(10f, 20f)
        val b = stroke(30f, 40f)
        assertFalse(sameStrokes(listOf(a, b), listOf(b, a)))
    }

    // ---- Drawing order ----------------------------------------------------------------------------

    @Test
    fun `tools sharing a level keep the order they were drawn in`() {
        // The default mixes every pen but the highlighter, so a pencil line drawn over a pen line
        // still paints over it — which is how ink behaved before there was any order to set.
        val pen = stroke(10f, 20f, ToolId.PEN)
        val pencil = stroke(10f, 20f, ToolId.PENCIL)
        val levels = inkLevels(
            listOf(layer(pen, pencil)), RenderOrder.DEFAULT, pageCount = 1, pageHeight = pageHeight,
            paged = true, selected = emptySet(),
        )

        val pens = levels.getValue(RenderOrder.DEFAULT.levelOf(RenderLayer.PEN)).buckets.pages[0]
        assertEquals(2, pens.size)
        assertSame(pen, pens[0])
        assertSame(pencil, pens[1])
    }

    @Test
    fun `each level is given only its own tools' strokes`() {
        val highlighter = stroke(10f, 20f, ToolId.HIGHLIGHTER)
        val pen = stroke(10f, 20f, ToolId.PEN)
        val order = RenderOrder.DEFAULT
        val levels = inkLevels(
            listOf(layer(pen, highlighter)), order, pageCount = 1, pageHeight = pageHeight,
            paged = false, selected = emptySet(),
        )

        assertEquals(listOf(highlighter), levels.getValue(order.levelOf(RenderLayer.HIGHLIGHTER)).buckets.pages[0])
        assertEquals(listOf(pen), levels.getValue(order.levelOf(RenderLayer.PEN)).buckets.pages[0])
        // Pictures and text are not ink and get no entry, however the order stacks them.
        assertFalse(levels.containsKey(order.levelOf(RenderLayer.TEXT)))
    }

    @Test
    fun `a selected stroke is lifted out of its level and handed back as that level's selection`() {
        // Drawn live under the drag at its own level's depth, and not also where it was.
        val pen = stroke(10f, 20f, ToolId.PEN)
        val highlighter = stroke(10f, 20f, ToolId.HIGHLIGHTER)
        val order = RenderOrder.DEFAULT
        val levels = inkLevels(
            listOf(layer(pen, highlighter)), order, pageCount = 1, pageHeight = pageHeight,
            paged = true, selected = setOf(highlighter),
        )

        val marked = levels.getValue(order.levelOf(RenderLayer.HIGHLIGHTER))
        assertEquals(emptyList<Stroke>(), marked.buckets.pages[0])
        assertEquals(listOf(highlighter), marked.selected)
        assertEquals(emptyList<Stroke>(), levels.getValue(order.levelOf(RenderLayer.PEN)).selected)
    }

    @Test
    fun `incremental handwriting matches a full rebuild across page breaks selections and undo`() {
        val order = RenderOrder.DEFAULT
        for (paged in listOf(true, false)) {
            val index = InkIndex(order, 3, pageHeight, paged)
            var current = layer(stroke(10f, 20f))
            fun check(selected: Set<Stroke> = emptySet()) {
                val blocks = listOf(current)
                val actual = index.update(blocks, selected)
                val expected = inkLevels(blocks, order, 3, pageHeight, paged, selected)
                for ((level, ink) in expected) {
                    val result = actual.getValue(level)
                    assertEquals(ink.buckets.pages, result.buckets.pages)
                    assertArrayEquals(ink.buckets.lastPage, result.buckets.lastPage)
                    assertEquals(ink.selected, result.selected)
                }
            }
            check()
            repeat(260) { i ->
                val y = i % 200f
                val added = stroke(y, y + 100f, if (i % 3 == 0) ToolId.HIGHLIGHTER else ToolId.PEN)
                val before = current
                current = current.copy(strokes = current.strokes.appending(added))
                check()
                if (i == 150) {
                    check(setOf(added))
                    check()
                    val after = current
                    current = before
                    check()
                    current = after
                    check()
                }
            }
        }
    }

    @Test
    fun `appending only invalidates the final recording and undo preserves complete runs`() {
        val original = List(256) { stroke(1f, 3f) }
        val added = original.appending(stroke(5f, 8f))
        val next = added.appending(stroke(9f, 10f))
        assertEquals(2, firstChangedRun(original, added))
        assertEquals(2, firstChangedRun(added, next))
        assertEquals(2, firstChangedRun(next, original))
        assertEquals(1, firstChangedRun(next, original.take(255)))
        assertEquals(0, firstChangedRun(next, next.reversed()))
        assertEquals(original, next.take(256))
    }

    @Test
    fun `small pans share the same ink window and magnification restores vectors`() {
        val window = InkWindow.around(10f, 290f, 800f, 0.8f)
        assertEquals(window, InkWindow.around(20f, 299f, 800f, 0.8f))
        assertTrue(window.raster)
        assertFalse(InkWindow.around(10f, 290f, 800f, 1.1f).raster)
        for (i in -100..4000 step 13) {
            val panned = InkWindow.around(i.toFloat(), i + 325f, 800f, 1f)
            assertTrue(panned.top <= i && panned.bottom >= i + 325f)
        }
    }
}
