package pl.dakil.notes.library

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import pl.dakil.notes.format.NoteKind
import pl.dakil.notes.model.RenderOrder
import pl.dakil.notes.ui.icons.NotesIcons
import pl.dakil.notes.ui.sheet.PreviewPainter
import pl.dakil.notes.ui.sheet.rememberPreviewPainter
import pl.dakil.notes.ui.theme.NoteContentTheme
import kotlin.math.roundToInt

data class PreviewKey(val ref: String, val modifiedAt: Long, val order: RenderOrder, val size: IntSize)

interface PreviewLoader {
    fun peek(key: PreviewKey): ImageBitmap?
    suspend fun load(note: LibraryItem.Note, key: PreviewKey, painter: PreviewPainter): ImageBitmap?
}

@Composable
fun NotePreviewBox(
    note: LibraryItem.Note,
    load: PreviewLoader,
    order: RenderOrder,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier.background(MaterialTheme.colorScheme.surfaceVariant), Alignment.Center) {
        val ink = note.summary.kind == NoteKind.INK
        if (ink && constraints.maxWidth > 0 && constraints.maxHeight > 0) {
            val scale = (480f / maxOf(constraints.maxWidth, constraints.maxHeight)).coerceAtMost(1f)
            val size = IntSize(
                (constraints.maxWidth * scale).roundToInt().coerceAtLeast(1),
                (constraints.maxHeight * scale).roundToInt().coerceAtLeast(1),
            )
            val request = PreviewKey(note.ref.value, note.modifiedAt, order, size)
            // Reset the remembered result too when the same card gets a new file timestamp.
            key(request) {
                NoteContentTheme {
                    val painter = rememberPreviewPainter()
                    val bitmap by produceState(load.peek(request), request) {
                        if (value == null) value = load.load(note, request, painter)
                    }
                    val current = bitmap
                    if (current == null) PreviewIcon(true)
                    else Image(current, null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
                }
            }
        } else PreviewIcon(ink)
    }
}

@Composable
private fun PreviewIcon(ink: Boolean) {
    Icon(
        imageVector = if (ink) NotesIcons.InkNote else NotesIcons.TextNote,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.size(20.dp),
    )
}
