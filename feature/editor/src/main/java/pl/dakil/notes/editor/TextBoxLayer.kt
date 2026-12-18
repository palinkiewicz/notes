package pl.dakil.notes.editor

import androidx.compose.ui.unit.Density
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import pl.dakil.notes.model.carriedBy
import pl.dakil.notes.model.Frame
import pl.dakil.notes.model.frame
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import pl.dakil.notes.editor.R
import pl.dakil.notes.editor.canvas.SelectionController
import pl.dakil.notes.ui.sheet.SheetPainter
import pl.dakil.notes.ui.sheet.inBlockFrame
import pl.dakil.notes.editor.markdown.MarkdownStaticText
import pl.dakil.notes.editor.markdown.MarkdownStyles
import pl.dakil.notes.model.BlockId
import pl.dakil.notes.model.Sheet
import pl.dakil.notes.model.TextBlock
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Every text box on the sheet that nobody is typing in, in the paper's own coordinates.
 *
 * Each is a [MarkdownStaticText] drawn from the same plan the editor renders, so "entering" a box
 * changes which component is mounted and nothing about how the text looks. The box that *is* being
 * typed in is drawn by [TextBoxChrome] instead, in the window's own pixels — see the note there on
 * why a live field cannot sit inside a scale transform.
 *
 * ### Why a box is clipped at the foot of its page
 *
 * A box grows downwards as it is typed into, and paper does not. Painting on past the bottom edge
 * would put words in the gap between two sheets and on the page below, neither of which will print
 * — the printer gets a slice of the strip, and everything past a page boundary is in the next
 * slice. So the box stops where the paper does and says so, and the user moves or resizes it from
 * there. What is on the screen is what comes out of the printer.
 *
 * The box's *frame* is not here: handles have to stay a finger wide at any zoom, so they live in
 * the window's coordinate space with the rest of the chrome. See [TextBoxChrome].
 */
@Composable
fun TextBoxLayer(
    pages: androidx.compose.runtime.State<IntRange>,
    sheet: Sheet,
    state: EditorUiState,
    viewModel: NoteViewModel,
    styles: MarkdownStyles,
    ptToPx: Float,
    paged: Boolean,
    /** Read at the moment of a tap, so the reach around a box is a constant size on screen. */
    zoom: () -> Float,
    /**
     * The live selection gesture, so a box being carried along with one follows the finger.
     *
     * Read at *placement* time, and at draw time for a sheared box: a selection moves, turns and
     * stretches a box but never changes the width its lines break at — see [carriedBy] — so nothing
     * has to be measured again as it travels.
     */
    controller: SelectionController,
    /** Called when the image tool is active and the user taps bare paper, with document coordinates. */
    onImageToolTap: ((x: Float, y: Float) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    // The one being edited is left out: it is drawn out in the window with its handles, and a
    // second copy here would show the text as it stood before the last keystroke, underneath.
    // Remembered because `textBlocks()` sorts by position, and comparing two boxes allocates a
    // mapped Rect for each — so re-deriving it on every recomposition made a note's worth of
    // garbage every time a stroke was committed.
    val format = sheet.format
    val moving = state.selection?.textBlocks.orEmpty()
    val window = pages.value
    val all = remember(sheet) { sheet.textBlocks() }
    val boxes = remember(all, state.editingTextBlock, moving, window, format) {
        all.filter { it.id != state.editingTextBlock && (it.id in moving || sheet.pageOf(it) in window) }
    }

    Layout(
        modifier = modifier.textBoxTaps(sheet, state, viewModel, ptToPx, paged, zoom, onImageToolTap),
        content = {
            for (box in boxes) {
                TextBoxContent(
                    box = box,
                    sheared = {
                        @Suppress("UNUSED_EXPRESSION")
                        controller.version
                        val at = liveFrame(box, moving, controller)
                        at.takeUnless { it.isOrthogonal }
                    },
                    state = state,
                    viewModel = viewModel,
                    styles = styles,
                    ptToPx = ptToPx,
                    pageBottomPt = (sheet.pageOf(box) + 1) * format.height,
                    modifier = Modifier.layoutId(box.id),
                )
            }
        },
    ) { measurables, constraints ->
        // By id rather than by scanning `boxes` per child: that scan made measuring the layer
        // quadratic in the number of boxes, which is paid on every layout pass of a long note.
        val byId = boxes.associateBy { it.id }
        val placed = measurables.mapNotNull { measurable ->
            val box = byId[measurable.layoutId] ?: return@mapNotNull null
            val width = (box.rect.width * ptToPx).roundToInt().coerceAtLeast(1)
            measurable.measure(Constraints(minWidth = width, maxWidth = width)) to box
        }
        layout(constraints.maxWidth, constraints.maxHeight) {
            // Read for its side effect, so a drag in progress re-places the boxes it is carrying
            // without recomposing or remeasuring one of them.
            @Suppress("UNUSED_EXPRESSION")
            controller.version
            val live = controller.live

            for ((placeable, box) in placed) {
                val at = liveFrame(box, moving, controller)
                val x = (at.left * ptToPx).roundToInt()
                val y = SheetPainter.documentYToStripPx(at.top, format, ptToPx, paged).roundToInt()
                when {
                    at.a == 1f && at.b == 0f && at.c == 0f && at.d == 1f -> placeable.place(x, y)
                    // A turn and a stretch along each of the box's own sides, which a layer can
                    // draw — and a layer keeps a tap on a task box landing on the box it shows.
                    at.isOrthogonal -> placeable.placeWithLayer(x, y) {
                        val down = kotlin.math.hypot(at.c, at.d)
                        rotationZ = Math.toDegrees(kotlin.math.atan2(at.b, at.a).toDouble()).toFloat()
                        scaleX = kotlin.math.hypot(at.a, at.b)
                        scaleY = if (at.a * at.d - at.b * at.c < 0f) -down else down
                        transformOrigin = TransformOrigin(0f, 0f)
                    }
                    // Sheared, which no layer can draw: placed at its corner and drawn through its
                    // matrix by TextBoxContent instead.
                    else -> placeable.place(x, y)
                }
            }
        }
    }
}

/** Where [box] stands this frame: carried by the selection gesture when it is part of one. */
private fun liveFrame(box: TextBlock, moving: Set<BlockId>, controller: SelectionController): Frame {
    val live = controller.live
    return (if (box.id in moving && !live.isIdentity) box.carriedBy(live) else box).frame()
}

/** One box's text, measured at its natural height and shown only as far as the paper reaches. */
@Composable
private fun TextBoxContent(
    box: TextBlock,
    /** The box's frame when it is sheared, so has to be drawn through its matrix; else null. */
    sheared: () -> Frame?,
    state: EditorUiState,
    viewModel: NoteViewModel,
    styles: MarkdownStyles,
    ptToPx: Float,
    pageBottomPt: Float,
    modifier: Modifier = Modifier,
) {
    val active = state.activeTextBlock == box.id
    // How far the box may grow before it runs off the paper, in this layer's own pixels.
    val roomPx = ((pageBottomPt - box.rect.top) * ptToPx).coerceAtLeast(1f)
    var hidden by remember(box.id) { mutableStateOf(0f) }

    Layout(
        modifier = modifier
            // A render node per box, so its text is recorded once and replayed from then on. Without
            // it every box shares the strip's display list, and anything else in the strip being
            // repainted — the ink under the pen, a pan — re-recorded the text of the whole note.
            .graphicsLayer()
            .drawWithContent {
                // Read here, in the draw phase, so a shear in progress repaints without a layout.
                val at = sheared()
                if (at == null) drawContent() else inBlockFrame(at, 0f, 0f) { this@drawWithContent.drawContent() }
            }
            .clipToBounds()
            .drawBehind { if (hidden > 0f) drawOverflowMarker() },
        content = {
            // The paper's density, which is the screen's own unless the strip is measured smaller
            // than usual (see StripScale): text keeps its size on the paper either way.
            CompositionLocalProvider(
                LocalDensity provides Density(ptToPx * DP_PER_PT, LocalDensity.current.fontScale),
            ) {
            MarkdownStaticText(
                markdown = box.markdown,
                styles = styles,
                modifier = Modifier.fillMaxWidth(),
                placeholder = if (active) stringResource(R.string.editor_type_here) else "",
                onToggleTask = if (state.isReadOnly) {
                    null
                } else {
                    { mark, checked -> viewModel.toggleTask(box.id, mark, checked) }
                },
            )
            }
        },
    ) { measurables, constraints ->
        val natural = measurables.first()
            .measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity))
        val height = min(natural.height.toFloat(), roomPx).roundToInt()
        hidden = natural.height - height.toFloat()

        // The measured height goes back into the document so the box's own rect says how tall it
        // is: that is what page operations, hit-testing and the next session's layout all read.
        viewModel.reportTextHeight(box.id, natural.height / ptToPx)

        layout(constraints.maxWidth, height) { natural.place(0, 0) }
    }
}

/**
 * The bar across the foot of a box whose text has run off the page.
 *
 * Drawn rather than written, and inside the sheet where it is scaled with the paper, because it
 * marks a place on the *page* — the line the printer will cut at. What is above it prints and what
 * is below it does not, and that is a fact about the document rather than about this screen.
 */
internal fun androidx.compose.ui.graphics.drawscope.DrawScope.drawOverflowMarker() {
    val height = (size.height * 0.02f).coerceIn(1.5f, 6f)
    drawRect(
        color = Color(0xFFB3261E),
        topLeft = Offset(0f, size.height - height),
        size = Size(size.width, height),
    )
}

/**
 * Taps on the paper, while the text tool is out.
 *
 * Nothing here is consumed, deliberately. The pan-and-zoom authority sits above this in the tree and
 * re-seeds itself off any frame it did not get, so a tap that is really the start of a drag has to
 * stay visible to it — and the field inside a box being edited has to keep getting the taps that
 * place its caret. What is left is the one thing this layer knows and nobody else does: which box,
 * if any, is under the finger.
 */
private fun Modifier.textBoxTaps(
    sheet: Sheet,
    state: EditorUiState,
    viewModel: NoteViewModel,
    ptToPx: Float,
    paged: Boolean,
    zoom: () -> Float,
    onImageToolTap: ((x: Float, y: Float) -> Unit)? = null,
): Modifier = if ((!state.textToolActive && !state.imageToolActive) || state.isReadOnly) {
    this
} else {
    pointerInput(sheet, state.editingTextBlock, state.activeTextBlock, state.textToolActive, state.imageToolActive, ptToPx, paged) {
        val slop = viewConfiguration.touchSlop
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            var travel = 0f
            var pointers = 1
            while (true) {
                val event = awaitPointerEvent()
                pointers = maxOf(pointers, event.changes.count { it.pressed })
                travel += event.changes.sumOf { it.positionChange().getDistance().toDouble() }.toFloat()
                if (event.changes.none { it.pressed }) break
            }
            // A drag was a pan and a second finger was a pinch; neither was a tap on the paper.
            if (travel > slop || pointers > 1) return@awaitEachGesture

            val x = down.position.x / ptToPx
            val y = SheetPainter.stripPxToDocumentY(down.position.y, sheet.format, ptToPx, paged)
            val hit = boxNear(sheet, x, y, pad = TapPadDp.toPx() / zoom() / ptToPx)
            when {
                // Image tool: on a tap notify the caller regardless of whether a box was hit.
                // If the tap hit an existing box, still open the dialog at that position — the
                // image will be inserted into a new block at the tapped coordinates.
                state.imageToolActive -> onImageToolTap?.invoke(x, y)

                hit != null -> viewModel.beginTextEditing(hit.id)
                // One tap on bare paper puts the caret away, and the next makes a box. Making one
                // straight away would scatter boxes across the page every time somebody tapped
                // outside the one they were typing in to stop typing in it.
                state.editingTextBlock != null || state.activeTextBlock != null ->
                    viewModel.clearTextSelection()

                else -> viewModel.createTextBlock(x, y)
            }
        }
    }
}

/**
 * The box [x], [y] is in or nearest to, within [pad] of it, or null.
 *
 * A finger is about seven millimetres across and a caret is one pixel, so a tap a hair outside a box
 * is a tap on it: aiming at a line of text and being given a *new, empty* box a few points below it
 * is the worst possible reading of a near miss. The reach is measured on the screen rather than on
 * the paper — divided back out through the zoom by the caller — because it is the finger's size that
 * decides it, not the document's.
 *
 * Ties go to the box latest in reading order, the way an exact hit did before there was any reach at
 * all: boxes are drawn in that order, so the last one is the one on top.
 */
private fun boxNear(sheet: Sheet, x: Float, y: Float, pad: Float): TextBlock? {
    var best: TextBlock? = null
    var bestDistance = Float.MAX_VALUE
    for (box in sheet.textBlocks()) {
        val rect = box.worldBounds()
        val dx = maxOf(rect.left - x, x - rect.right, 0f)
        val dy = maxOf(rect.top - y, y - rect.bottom, 0f)
        val distance = maxOf(dx, dy)
        if (distance <= pad && distance <= bestDistance) {
            best = box
            bestDistance = distance
        }
    }
    return best
}

/** How far outside a box still counts as a tap on it. Roughly half a fingertip. */
private val TapPadDp = 10.dp

/** A point is 160/72 dp, so a sheet measured at [ptToPx] pixels a point has this many dp a pixel, inverted. */
internal const val DP_PER_PT = 72f / 160f
