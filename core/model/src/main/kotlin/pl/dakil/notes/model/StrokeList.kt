package pl.dakil.notes.model

/** Immutable handwriting snapshots share completed chunks across undo steps. */
private class StrokeList(
    val chunks: List<List<Stroke>>,
    override val size: Int,
    val bottom: Float,
    val previous: Any,
) : AbstractList<Stroke>(), RandomAccess {
    // A token proves a single append without keeping a chain of discarded undo states alive.
    val token = Any()

    override fun get(index: Int): Stroke {
        if (index !in indices) throw IndexOutOfBoundsException(index.toString())
        return chunks[index / CHUNK][index % CHUNK]
    }
}

private const val CHUNK = 128

fun List<Stroke>.appending(stroke: Stroke): List<Stroke> {
    val old = this as? StrokeList
    val chunks = old?.chunks ?: chunked(CHUNK)
    val next = if (size % CHUNK == 0) chunks + listOf(listOf(stroke))
    else chunks.toMutableList().also { it[it.lastIndex] = it.last() + stroke }
    val bottom = old?.bottom ?: maxOfOrNull { it.coreBounds.bottom } ?: 0f
    return StrokeList(next, size + 1, maxOf(bottom, stroke.coreBounds.bottom), old?.token ?: this)
}

fun List<Stroke>.isAppendOf(before: List<Stroke>): Boolean =
    this is StrokeList && previous === ((before as? StrokeList)?.token ?: before)

internal fun List<Stroke>.cachedBottom(): Float? = (this as? StrokeList)?.bottom
